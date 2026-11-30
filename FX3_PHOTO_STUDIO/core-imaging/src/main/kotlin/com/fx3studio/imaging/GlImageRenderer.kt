package com.fx3studio.imaging

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.GLUtils
import android.util.Log
import com.fx3studio.domain.imaging.ColorPipeline
import com.fx3studio.domain.imaging.EditParams
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * GPU (OpenGL ES 3.0, off-screen EGL pbuffer) implementation of the edit pipeline. The colour math mirrors
 * [ColorPipeline] exactly; noise reduction, clarity and sharpening are close approximations of the CPU filters.
 * Must be used from a single thread (see [ImageRenderer]).
 */
class GlImageRenderer private constructor(
    private val display: EGLDisplay,
    private val context: EGLContext,
    private val surface: EGLSurface,
) {
    val maxTextureSize: Int
    private val colorProgram: Int
    private val finishProgram: Int
    private val quad: FloatBuffer = ByteBuffer.allocateDirect(4 * 4 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f, -1f, 0f, 0f, 1f, -1f, 1f, 0f, -1f, 1f, 0f, 1f, 1f, 1f, 1f, 1f)); position(0)
    }

    init {
        makeCurrent()
        val v = IntArray(1); GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, v, 0); maxTextureSize = v[0]
        colorProgram = link(VERTEX, COLOR_FRAGMENT)
        finishProgram = link(VERTEX, FINISH_FRAGMENT)
    }

    private fun makeCurrent() { EGL14.eglMakeCurrent(display, surface, surface, context) }

    fun canRender(w: Int, h: Int) = w <= maxTextureSize && h <= maxTextureSize

    fun render(src: Bitmap, p: EditParams, seed: Int = 1): Bitmap {
        makeCurrent()
        val w = src.width; val h = src.height
        val pipe = ColorPipeline(p)
        val srcTex = texture(); GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, src, 0)
        val curveTex = texture(); uploadRgb(curveTex, 256, FloatArray(256 * 3) { i -> when (i % 3) { 0 -> pipe.lutR[i / 3]; 1 -> pipe.lutG[i / 3]; else -> pipe.lutB[i / 3] } })
        val hslTex = texture(); uploadRgb(hslTex, 360, FloatArray(360 * 3) { i ->
            val d = i / 3
            when (i % 3) { 0 -> (pipe.hueShift[d] / 30f + 1f) / 2f; 1 -> (pipe.satScale[d] - 1f + 1f) / 2f; else -> (pipe.lumShift[d] / 0.25f + 1f) / 2f }
        })
        // Pass 1: noise reduction + colour pipeline into an FBO texture (with mipmaps for clarity).
        val midTex = texture(); GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        val fbo = IntArray(1); GLES30.glGenFramebuffers(1, fbo, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0])
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, midTex, 0)
        GLES30.glViewport(0, 0, w, h)
        GLES30.glUseProgram(colorProgram)
        bind(colorProgram, "uTex", 0, srcTex); bind(colorProgram, "uCurve", 1, curveTex); bind(colorProgram, "uHsl", 2, hslTex)
        u2(colorProgram, "uTexel", 1f / w, 1f / h)
        u1(colorProgram, "uNr", p.noiseReduction)
        u3(colorProgram, "uGain", pipe.rGain * pipe.exposureGain, pipe.gGain * pipe.exposureGain, pipe.bGain * pipe.exposureGain)
        u1(colorProgram, "uHighlights", p.highlights); u1(colorProgram, "uShadows", p.shadows); u1(colorProgram, "uContrast", p.contrast)
        u1(colorProgram, "uSat", p.saturation); u1(colorProgram, "uVib", p.vibrance); u1(colorProgram, "uFade", p.fade)
        i1(colorProgram, "uMono", if (p.monochrome) 1 else 0); i1(colorProgram, "uCurves", if (pipe.curvesActive) 1 else 0); i1(colorProgram, "uHslOn", if (pipe.hslActive) 1 else 0)
        u3(colorProgram, "uShadowTint", pipe.shadowTint[0], pipe.shadowTint[1], pipe.shadowTint[2])
        u3(colorProgram, "uHighTint", pipe.highlightTint[0], pipe.highlightTint[1], pipe.highlightTint[2])
        u1(colorProgram, "uSplitS", p.splitShadowAmount); u1(colorProgram, "uSplitH", p.splitHighlightAmount)
        draw(colorProgram)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, midTex); GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)

        // Pass 2: clarity, sharpening, vignette and grain into the output FBO.
        val outTex = texture(); GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, outTex, 0)
        GLES30.glUseProgram(finishProgram)
        bind(finishProgram, "uTex", 0, midTex)
        u2(finishProgram, "uTexel", 1f / w, 1f / h)
        u1(finishProgram, "uClarity", p.clarity); u1(finishProgram, "uSharp", p.sharpness)
        u1(finishProgram, "uVignette", p.vignette); u1(finishProgram, "uGrain", p.grain)
        val radius = max(2, min(w, h) / 60)
        u1(finishProgram, "uBlurLod", (ln(radius * 2.0) / ln(2.0)).toFloat())
        i1(finishProgram, "uSeed", seed)
        draw(finishProgram)

        val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
        val err = GLES30.glGetError()
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glDeleteFramebuffers(1, fbo, 0)
        GLES30.glDeleteTextures(5, intArrayOf(srcTex, curveTex, hslTex, midTex, outTex), 0)
        if (err != GLES30.GL_NO_ERROR) throw IllegalStateException("GL error 0x%X".format(err))
        buf.position(0)
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.copyPixelsFromBuffer(buf) }
    }

    fun release() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, surface)
        EGL14.eglDestroyContext(display, context)
        EGL14.eglTerminate(display)
    }

    private fun texture(): Int {
        val t = IntArray(1); GLES30.glGenTextures(1, t, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        return t[0]
    }

    private fun uploadRgb(tex: Int, width: Int, values: FloatArray) {
        val b = ByteBuffer.allocateDirect(width * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until width) {
            for (c in 0 until 3) b.put((values[i * 3 + c].coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte())
            b.put(0xFF.toByte())
        }
        b.position(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, width, 1, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, b)
    }

    private fun draw(program: Int) {
        val pos = GLES30.glGetAttribLocation(program, "aPos"); val uv = GLES30.glGetAttribLocation(program, "aUv")
        quad.position(0); GLES30.glVertexAttribPointer(pos, 2, GLES30.GL_FLOAT, false, 16, quad); GLES30.glEnableVertexAttribArray(pos)
        quad.position(2); GLES30.glVertexAttribPointer(uv, 2, GLES30.GL_FLOAT, false, 16, quad); GLES30.glEnableVertexAttribArray(uv)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun bind(p: Int, name: String, unit: Int, tex: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(p, name), unit)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }
    private fun u1(p: Int, n: String, v: Float) = GLES30.glUniform1f(GLES30.glGetUniformLocation(p, n), v)
    private fun i1(p: Int, n: String, v: Int) = GLES30.glUniform1i(GLES30.glGetUniformLocation(p, n), v)
    private fun u2(p: Int, n: String, a: Float, b: Float) = GLES30.glUniform2f(GLES30.glGetUniformLocation(p, n), a, b)
    private fun u3(p: Int, n: String, a: Float, b: Float, c: Float) = GLES30.glUniform3f(GLES30.glGetUniformLocation(p, n), a, b, c)

    private fun compile(type: Int, src: String): Int {
        val s = GLES30.glCreateShader(type); GLES30.glShaderSource(s, src); GLES30.glCompileShader(s)
        val ok = IntArray(1); GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) throw IllegalStateException("Shader compile failed: " + GLES30.glGetShaderInfoLog(s))
        return s
    }

    private fun link(v: String, f: String): Int {
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, compile(GLES30.GL_VERTEX_SHADER, v)); GLES30.glAttachShader(p, compile(GLES30.GL_FRAGMENT_SHADER, f))
        GLES30.glLinkProgram(p)
        val ok = IntArray(1); GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw IllegalStateException("Program link failed: " + GLES30.glGetProgramInfoLog(p))
        return p
    }

    companion object {
        private const val TAG = "GlImageRenderer"

        /** Creates a renderer, or returns null if OpenGL ES 3 is unavailable (the CPU path is then used). */
        fun create(): GlImageRenderer? = runCatching {
            val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val ver = IntArray(2)
            check(EGL14.eglInitialize(display, ver, 0, ver, 1)) { "eglInitialize failed" }
            val attribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, 0x40 /* EGL_OPENGL_ES3_BIT_KHR */, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1); val num = IntArray(1)
            check(EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, num, 0) && num[0] > 0) { "no ES3 config" }
            val ctx = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
            check(ctx != EGL14.EGL_NO_CONTEXT) { "context failed" }
            val surface = EGL14.eglCreatePbufferSurface(display, configs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
            GlImageRenderer(display, ctx, surface)
        }.onFailure { Log.w(TAG, "GPU renderer unavailable, using CPU: ${it.message}") }.getOrNull()

        private const val VERTEX = """#version 300 es
in vec2 aPos; in vec2 aUv; out vec2 vUv;
void main() { vUv = aUv; gl_Position = vec4(aPos, 0.0, 1.0); }"""

        private const val COLOR_FRAGMENT = """#version 300 es
precision highp float;
in vec2 vUv; out vec4 fragColor;
uniform sampler2D uTex; uniform sampler2D uCurve; uniform sampler2D uHsl;
uniform vec2 uTexel; uniform float uNr; uniform vec3 uGain;
uniform float uHighlights; uniform float uShadows; uniform float uContrast; uniform float uSat; uniform float uVib; uniform float uFade;
uniform int uMono; uniform int uCurves; uniform int uHslOn;
uniform vec3 uShadowTint; uniform vec3 uHighTint; uniform float uSplitS; uniform float uSplitH;
float luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
vec3 rgb2hsl(vec3 c) {
  float mx = max(c.r, max(c.g, c.b)); float mn = min(c.r, min(c.g, c.b)); float l = (mx + mn) * 0.5;
  if (mx - mn < 1e-6) return vec3(0.0, 0.0, l);
  float d = mx - mn; float s = l > 0.5 ? d / (2.0 - mx - mn) : d / (mx + mn); float h;
  if (mx == c.r) h = (c.g - c.b) / d + (c.g < c.b ? 6.0 : 0.0); else if (mx == c.g) h = (c.b - c.r) / d + 2.0; else h = (c.r - c.g) / d + 4.0;
  return vec3(h / 6.0, s, l);
}
float hue2(float p, float q, float t) {
  if (t < 0.0) t += 1.0; if (t > 1.0) t -= 1.0;
  if (t < 1.0/6.0) return p + (q - p) * 6.0 * t; if (t < 0.5) return q; if (t < 2.0/3.0) return p + (q - p) * (2.0/3.0 - t) * 6.0; return p;
}
vec3 hsl2rgb(vec3 h) {
  if (h.y <= 0.0) return vec3(h.z);
  float q = h.z < 0.5 ? h.z * (1.0 + h.y) : h.z + h.y - h.z * h.y; float p = 2.0 * h.z - q;
  return vec3(hue2(p, q, h.x + 1.0/3.0), hue2(p, q, h.x), hue2(p, q, h.x - 1.0/3.0));
}
float lut(float v, int ch) { vec3 c = texture(uCurve, vec2(v * 255.0 / 256.0 + 0.5 / 256.0, 0.5)).rgb; return ch == 0 ? c.r : (ch == 1 ? c.g : c.b); }
void main() {
  vec4 src = texture(uTex, vUv); vec3 c = src.rgb;
  if (uNr > 0.0) {
    vec3 m = vec3(0.0);
    for (int y = -1; y <= 1; y++) for (int x = -1; x <= 1; x++) m += texture(uTex, vUv + vec2(float(x), float(y)) * uTexel).rgb;
    m /= 9.0; vec3 df = abs(c - m); float diff = (df.r + df.g + df.b) / 3.0;
    c = mix(c, m, uNr * exp(-diff * 40.0));
  }
  c *= uGain;
  if (uHighlights != 0.0 || uShadows != 0.0) {
    float l = clamp(luma(c), 0.0, 1.0); float d = 0.35 * (uShadows * (1.0 - l) * (1.0 - l) + uHighlights * l * l); c += d;
  }
  if (uContrast != 0.0) c = (c - 0.5) * (1.0 + uContrast) + 0.5;
  c = clamp(c, 0.0, 1.0);
  if (uCurves == 1) c = vec3(lut(c.r, 0), lut(c.g, 1), lut(c.b, 2));
  if (uSat != 0.0 || uVib != 0.0) {
    float l = luma(c); float cs = max(c.r, max(c.g, c.b)) - min(c.r, min(c.g, c.b));
    float f = (1.0 + uSat) * (1.0 + uVib * (1.0 - cs)); c = clamp(l + (c - l) * f, 0.0, 1.0);
  }
  if (uHslOn == 1) {
    vec3 h = rgb2hsl(c);
    if (h.y > 1e-4) {
      float deg = floor(mod(h.x * 360.0, 360.0));
      vec3 a = texture(uHsl, vec2((deg + 0.5) / 360.0, 0.5)).rgb * 2.0 - 1.0;
      float hh = fract(h.x + a.x * 30.0 / 360.0);
      float s = clamp(h.y * (1.0 + a.y), 0.0, 1.0);
      float l = clamp(h.z + a.z * 0.25 * h.y, 0.0, 1.0);
      c = hsl2rgb(vec3(hh, s, l));
    }
  }
  if (uSplitS > 0.0 || uSplitH > 0.0) {
    float l = clamp(luma(c), 0.0, 1.0);
    c += (uShadowTint - 0.5) * ((1.0 - l) * (1.0 - l) * uSplitS * 0.5) + (uHighTint - 0.5) * (l * l * uSplitH * 0.5);
  }
  if (uFade > 0.0) { float f = uFade * 0.15; c = f + c * (1.0 - f); }
  if (uMono == 1) c = vec3(dot(c, vec3(0.30, 0.59, 0.11)));
  fragColor = vec4(clamp(c, 0.0, 1.0), src.a);
}"""

        private const val FINISH_FRAGMENT = """#version 300 es
precision highp float;
precision highp int;
in vec2 vUv; out vec4 fragColor;
uniform sampler2D uTex; uniform vec2 uTexel; uniform float uClarity; uniform float uSharp; uniform float uVignette; uniform float uGrain;
uniform float uBlurLod; uniform int uSeed;
float luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
float grain(ivec2 p) {
  uint h = uint(p.x) * 374761393u + uint(p.y) * 668265263u + uint(uSeed) * 982451653u;
  h = (h ^ (h >> 13u)) * 1274126177u; h = h ^ (h >> 16u);
  return float(h & 65535u) / 65535.0 - 0.5;
}
void main() {
  vec4 src = textureLod(uTex, vUv, 0.0); vec3 c = src.rgb; float l = luma(c);
  if (uClarity != 0.0) {
    float b = luma(textureLod(uTex, vUv, uBlurLod).rgb);
    float mid = 1.0 - (2.0 * l - 1.0) * (2.0 * l - 1.0);
    c += (l - b) * uClarity * 1.2 * mid;
  }
  if (uSharp > 0.0) {
    float m = 0.0;
    for (int y = -1; y <= 1; y++) for (int x = -1; x <= 1; x++) m += luma(textureLod(uTex, vUv + vec2(float(x), float(y)) * uTexel, 0.0).rgb);
    c += (l - m / 9.0) * uSharp * 2.0;
  }
  if (uVignette != 0.0) {
    vec2 n = vUv * 2.0 - 1.0; float d = length(n) / 1.41421356;
    c *= 1.0 + uVignette * 0.8 * smoothstep(0.35, 1.0, d);
  }
  if (uGrain > 0.0) c += grain(ivec2(gl_FragCoord.xy)) * uGrain * 0.18;
  fragColor = vec4(clamp(c, 0.0, 1.0), src.a);
}"""
    }
}
