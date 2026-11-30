package com.fx3studio.domain.background

import com.fx3studio.domain.imaging.ColorPipeline
import com.fx3studio.domain.imaging.CpuImageProcessor
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

enum class BackgroundCategory {
    PROFESSIONAL_STUDIO, WHITE_GREY_STUDIO, LUXURY, CINEMATIC, NATURE, FAMILY, CHILDREN, CORPORATE, FASHION, VINTAGE, ARTISTIC, AI_GENERATED,
}

/** A built-in backdrop: rendered procedurally at any resolution (no stock photography is bundled). */
data class BackdropSpec(val id: String, val category: BackgroundCategory, val nameEn: String, val nameAr: String, val nameDe: String, val seed: Int)

private class Canvas(val w: Int, val h: Int) {
    val r = FloatArray(w * h); val g = FloatArray(w * h); val b = FloatArray(w * h)
    fun fill(c: Rgb) { r.fill(c.r); g.fill(c.g); b.fill(c.b) }
    fun toPixels() = IntArray(w * h) { CpuImageProcessor.pack(255, r[it], g[it], b[it]) }
}

data class Rgb(val r: Float, val g: Float, val b: Float) {
    fun mix(o: Rgb, t: Float) = Rgb(r + (o.r - r) * t, g + (o.g - g) * t, b + (o.b - b) * t)
    companion object { fun hex(v: Int) = Rgb((v shr 16 and 0xFF) / 255f, (v shr 8 and 0xFF) / 255f, (v and 0xFF) / 255f) }
}

/** Deterministic procedural backdrop generator. Same id + size → identical pixels. */
object BackdropRenderer {
    val CATALOG: List<BackdropSpec> = listOf(
        BackdropSpec("studio_muslin_blue", BackgroundCategory.PROFESSIONAL_STUDIO, "Painted muslin – blue grey", "قماش مرسوم – أزرق رمادي", "Bemalter Musselin – Blaugrau", 11),
        BackdropSpec("studio_muslin_brown", BackgroundCategory.PROFESSIONAL_STUDIO, "Painted canvas – warm brown", "قماش مرسوم – بني دافئ", "Leinwand – Warmbraun", 12),
        BackdropSpec("studio_spot_charcoal", BackgroundCategory.PROFESSIONAL_STUDIO, "Charcoal with spotlight", "فحمي مع إضاءة مركزة", "Anthrazit mit Spot", 13),
        BackdropSpec("studio_white", BackgroundCategory.WHITE_GREY_STUDIO, "High-key white", "أبيض احترافي", "High-Key Weiß", 21),
        BackdropSpec("studio_light_grey", BackgroundCategory.WHITE_GREY_STUDIO, "Light grey seamless", "رمادي فاتح", "Hellgrau nahtlos", 22),
        BackdropSpec("studio_grey", BackgroundCategory.WHITE_GREY_STUDIO, "Studio grey with glow", "رمادي استوديو", "Studiograu mit Licht", 23),
        BackdropSpec("luxury_gold", BackgroundCategory.LUXURY, "Gold bokeh", "ذهبي فاخر", "Gold-Bokeh", 31),
        BackdropSpec("luxury_black", BackgroundCategory.LUXURY, "Royal black", "أسود ملكي", "Königliches Schwarz", 32),
        BackdropSpec("luxury_velvet", BackgroundCategory.LUXURY, "Burgundy velvet", "مخمل عنابي", "Burgunder Samt", 33),
        BackdropSpec("cinematic_teal_orange", BackgroundCategory.CINEMATIC, "Teal & orange light beams", "سينمائي – أشعة", "Teal & Orange Lichtstrahlen", 41),
        BackdropSpec("cinematic_night_city", BackgroundCategory.CINEMATIC, "Night city bokeh", "مدينة ليلية", "Nachtstadt-Bokeh", 42),
        BackdropSpec("cinematic_haze", BackgroundCategory.CINEMATIC, "Smoky backlight", "إضاءة خلفية ضبابية", "Rauchiges Gegenlicht", 43),
        BackdropSpec("nature_garden", BackgroundCategory.NATURE, "Garden bokeh", "طبيعة وحدائق", "Garten-Bokeh", 51),
        BackdropSpec("nature_golden_hour", BackgroundCategory.NATURE, "Golden hour", "الساعة الذهبية", "Goldene Stunde", 52),
        BackdropSpec("nature_spring", BackgroundCategory.NATURE, "Spring greens", "ربيع أخضر", "Frühlingsgrün", 53),
        BackdropSpec("family_warm_home", BackgroundCategory.FAMILY, "Warm home lights", "عائلي دافئ", "Warmes Zuhause", 61),
        BackdropSpec("family_soft_cream", BackgroundCategory.FAMILY, "Soft cream window light", "كريمي ناعم", "Cremiges Fensterlicht", 62),
        BackdropSpec("children_pastel", BackgroundCategory.CHILDREN, "Pastel dream", "أطفال – ألوان باستيل", "Pastelltraum", 71),
        BackdropSpec("children_sky", BackgroundCategory.CHILDREN, "Soft sky", "سماء ناعمة", "Sanfter Himmel", 72),
        BackdropSpec("corporate_office", BackgroundCategory.CORPORATE, "Modern office (defocused)", "شركات وأعمال", "Modernes Büro (unscharf)", 81),
        BackdropSpec("corporate_blue", BackgroundCategory.CORPORATE, "Corporate blue gradient", "أزرق مؤسسي", "Business-Blau", 82),
        BackdropSpec("fashion_coral", BackgroundCategory.FASHION, "Coral seamless", "أزياء – مرجاني", "Koralle nahtlos", 91),
        BackdropSpec("fashion_teal", BackgroundCategory.FASHION, "Deep teal seamless", "أزياء – أزرق مخضر", "Petrol nahtlos", 92),
        BackdropSpec("fashion_editorial", BackgroundCategory.FASHION, "Editorial grey sweep", "رمادي تحريري", "Editorial-Grau", 93),
        BackdropSpec("vintage_sepia", BackgroundCategory.VINTAGE, "Sepia canvas", "كلاسيكي بني داكن", "Sepia-Leinwand", 101),
        BackdropSpec("vintage_old_master", BackgroundCategory.VINTAGE, "Old master", "لوحة كلاسيكية", "Alter Meister", 102),
        BackdropSpec("artistic_flow", BackgroundCategory.ARTISTIC, "Colour flow", "تدفق لوني", "Farbfluss", 111),
        BackdropSpec("artistic_splash", BackgroundCategory.ARTISTIC, "Colour splash", "ألوان فنية", "Farbspritzer", 112),
    )

    fun find(id: String) = CATALOG.firstOrNull { it.id == id }

    fun render(id: String, w: Int, h: Int): IntArray {
        val spec = find(id) ?: throw IllegalArgumentException("Unknown backdrop $id")
        val c = Canvas(w, h)
        val rnd = Random(spec.seed)
        when (id) {
            "studio_muslin_blue" -> { painted(c, Rgb.hex(0x3E5368), Rgb.hex(0x7C93A8), spec.seed, 0.9f); radial(c, 0.45f, 0.4f, 0.55f, Rgb.hex(0xA9BCCB), 0.35f); vignette(c, 0.55f) }
            "studio_muslin_brown" -> { painted(c, Rgb.hex(0x3B2A20), Rgb.hex(0x8A6A50), spec.seed, 0.9f); radial(c, 0.5f, 0.42f, 0.5f, Rgb.hex(0xC29B78), 0.3f); vignette(c, 0.6f) }
            "studio_spot_charcoal" -> { c.fill(Rgb.hex(0x1A1C20)); painted(c, Rgb.hex(0x15171A), Rgb.hex(0x2B2F35), spec.seed, 0.35f); radial(c, 0.5f, 0.45f, 0.42f, Rgb.hex(0x6B717A), 0.75f); vignette(c, 0.5f) }
            "studio_white" -> { sweep(c, Rgb.hex(0xF4F5F6), Rgb.hex(0xFFFFFF), Rgb.hex(0xE6E8EA)); radial(c, 0.5f, 0.45f, 0.7f, Rgb.hex(0xFFFFFF), 0.5f); vignette(c, 0.12f) }
            "studio_light_grey" -> { sweep(c, Rgb.hex(0xC9CCD0), Rgb.hex(0xDDE0E3), Rgb.hex(0xB9BDC2)); vignette(c, 0.2f) }
            "studio_grey" -> { sweep(c, Rgb.hex(0x6F747B), Rgb.hex(0x8A9097), Rgb.hex(0x5C6168)); radial(c, 0.5f, 0.42f, 0.45f, Rgb.hex(0xB2B7BD), 0.55f); vignette(c, 0.35f) }
            "luxury_gold" -> { gradient(c, Rgb.hex(0x2A1C0C), Rgb.hex(0x120C06)); radial(c, 0.5f, 0.5f, 0.6f, Rgb.hex(0x5A3C14), 0.6f)
                bokeh(c, rnd, 55, listOf(Rgb.hex(0xE8B54A), Rgb.hex(0xF7D27A), Rgb.hex(0xB9832C)), 0.025f, 0.085f, 0.55f); vignette(c, 0.45f) }
            "luxury_black" -> { c.fill(Rgb.hex(0x07070A)); painted(c, Rgb.hex(0x050507), Rgb.hex(0x1A1714), spec.seed, 0.3f); radial(c, 0.82f, 0.25f, 0.45f, Rgb.hex(0x5C4A2A), 0.35f); radial(c, 0.5f, 0.5f, 0.45f, Rgb.hex(0x222226), 0.5f) }
            "luxury_velvet" -> { gradient(c, Rgb.hex(0x4A0D18), Rgb.hex(0x1E0509)); folds(c, Rgb.hex(0x7A1A2A), 9, 0.45f); radial(c, 0.5f, 0.38f, 0.5f, Rgb.hex(0x8C2436), 0.35f); vignette(c, 0.55f) }
            "cinematic_teal_orange" -> { gradient(c, Rgb.hex(0x0B2A33), Rgb.hex(0x06151B)); beams(c, rnd, 5, Rgb.hex(0xFFA35A), 0.35f); haze(c, spec.seed, Rgb.hex(0x2E6E78), 0.35f); vignette(c, 0.5f) }
            "cinematic_night_city" -> { gradient(c, Rgb.hex(0x0A0F1E), Rgb.hex(0x05070D))
                bokeh(c, rnd, 90, listOf(Rgb.hex(0xFF9E3D), Rgb.hex(0x4FA3FF), Rgb.hex(0xFFD27A), Rgb.hex(0xE04B6A)), 0.012f, 0.05f, 0.6f, yBias = 0.55f); vignette(c, 0.4f) }
            "cinematic_haze" -> { c.fill(Rgb.hex(0x101214)); haze(c, spec.seed, Rgb.hex(0x5D6670), 0.7f); radial(c, 0.65f, 0.2f, 0.5f, Rgb.hex(0xD9D2C3), 0.65f); vignette(c, 0.5f) }
            "nature_garden" -> { gradient(c, Rgb.hex(0x6F9A4A), Rgb.hex(0x2F4D22)); haze(c, spec.seed, Rgb.hex(0x9CC46A), 0.4f)
                bokeh(c, rnd, 70, listOf(Rgb.hex(0xC8E38A), Rgb.hex(0x6FA347), Rgb.hex(0xF2F0B5), Rgb.hex(0x3F6E2B)), 0.02f, 0.09f, 0.45f); vignette(c, 0.3f) }
            "nature_golden_hour" -> { gradient(c, Rgb.hex(0xF6C77E), Rgb.hex(0x6E5A2E)); radial(c, 0.75f, 0.2f, 0.45f, Rgb.hex(0xFFF0C9), 0.8f)
                bokeh(c, rnd, 50, listOf(Rgb.hex(0xFFE0A0), Rgb.hex(0xF5B25C), Rgb.hex(0xFFF4D6)), 0.02f, 0.08f, 0.45f); haze(c, spec.seed, Rgb.hex(0x8A7A3A), 0.3f); vignette(c, 0.25f) }
            "nature_spring" -> { gradient(c, Rgb.hex(0xBFDDA0), Rgb.hex(0x5E8D3C)); bokeh(c, rnd, 60, listOf(Rgb.hex(0xE8F5C8), Rgb.hex(0xA7D07A), Rgb.hex(0xFFFFFF)), 0.015f, 0.07f, 0.4f); vignette(c, 0.2f) }
            "family_warm_home" -> { gradient(c, Rgb.hex(0x6B4A30), Rgb.hex(0x2E2018)); windows(c, rnd, Rgb.hex(0xF3D9A8), 0.55f)
                bokeh(c, rnd, 45, listOf(Rgb.hex(0xFFC56E), Rgb.hex(0xFFE3B0), Rgb.hex(0xE89A4A)), 0.02f, 0.07f, 0.5f); vignette(c, 0.4f) }
            "family_soft_cream" -> { gradient(c, Rgb.hex(0xF2E6D3), Rgb.hex(0xD6C3A6)); radial(c, 0.2f, 0.25f, 0.6f, Rgb.hex(0xFFF8EC), 0.6f); painted(c, Rgb.hex(0xE3D3BA), Rgb.hex(0xF5EBDB), spec.seed, 0.25f); vignette(c, 0.2f) }
            "children_pastel" -> { diagonal(c, Rgb.hex(0xFAD2E1), Rgb.hex(0xC9E4F6), Rgb.hex(0xFFF1C1))
                bokeh(c, rnd, 40, listOf(Rgb.hex(0xFFFFFF), Rgb.hex(0xFFD6E7), Rgb.hex(0xD5F0FF), Rgb.hex(0xFFF6C8)), 0.02f, 0.06f, 0.5f) }
            "children_sky" -> { gradient(c, Rgb.hex(0x8EC5F2), Rgb.hex(0xE6F3FD)); clouds(c, spec.seed) }
            "corporate_office" -> { gradient(c, Rgb.hex(0x9FB3C6), Rgb.hex(0x5D6E80)); windows(c, rnd, Rgb.hex(0xEAF2FA), 0.7f); haze(c, spec.seed, Rgb.hex(0xB9C7D4), 0.25f); vignette(c, 0.2f) }
            "corporate_blue" -> { gradient(c, Rgb.hex(0x1F3B5C), Rgb.hex(0x0E1E33)); radial(c, 0.5f, 0.4f, 0.55f, Rgb.hex(0x3E6A96), 0.55f); vignette(c, 0.35f) }
            "fashion_coral" -> { sweep(c, Rgb.hex(0xE86F5C), Rgb.hex(0xF08C79), Rgb.hex(0xC9563F)); radial(c, 0.5f, 0.4f, 0.5f, Rgb.hex(0xFFA996), 0.35f); vignette(c, 0.3f) }
            "fashion_teal" -> { sweep(c, Rgb.hex(0x0F4C5C), Rgb.hex(0x16687C), Rgb.hex(0x0B3946)); radial(c, 0.5f, 0.4f, 0.5f, Rgb.hex(0x2A8DA3), 0.35f); vignette(c, 0.35f) }
            "fashion_editorial" -> { sweep(c, Rgb.hex(0x8D8F91), Rgb.hex(0xA3A5A7), Rgb.hex(0x6D6F71)); painted(c, Rgb.hex(0x7E8082), Rgb.hex(0xA7A9AB), spec.seed, 0.2f); vignette(c, 0.3f) }
            "vintage_sepia" -> { painted(c, Rgb.hex(0x5A4630), Rgb.hex(0xB0946A), spec.seed, 1f); radial(c, 0.5f, 0.45f, 0.5f, Rgb.hex(0xD8C29A), 0.3f); grainy(c, rnd, 0.05f); vignette(c, 0.7f) }
            "vintage_old_master" -> { painted(c, Rgb.hex(0x1E1610), Rgb.hex(0x5A4430), spec.seed, 1f); radial(c, 0.35f, 0.35f, 0.4f, Rgb.hex(0x7E6346), 0.45f); vignette(c, 0.8f) }
            "artistic_flow" -> flow(c, spec.seed)
            "artistic_splash" -> { c.fill(Rgb.hex(0xF4F1EA)); splashes(c, rnd); vignette(c, 0.15f) }
        }
        return c.toPixels()
    }

    // ------------------------------------------------------------------ primitives
    private fun gradient(c: Canvas, top: Rgb, bottom: Rgb) {
        for (y in 0 until c.h) { val col = top.mix(bottom, y / (c.h - 1f)); for (x in 0 until c.w) set(c, y * c.w + x, col) }
    }

    private fun diagonal(c: Canvas, a: Rgb, b: Rgb, d: Rgb) {
        for (y in 0 until c.h) for (x in 0 until c.w) {
            val t = (x.toFloat() / c.w + y.toFloat() / c.h) / 2f
            set(c, y * c.w + x, if (t < 0.5f) a.mix(b, t * 2) else b.mix(d, (t - 0.5f) * 2))
        }
    }

    /** Seamless paper sweep: wall colour, brighter horizon band, darker floor. */
    private fun sweep(c: Canvas, wall: Rgb, horizon: Rgb, floor: Rgb) {
        for (y in 0 until c.h) {
            val t = y / (c.h - 1f)
            val col = when {
                t < 0.62f -> wall.mix(horizon, (t / 0.62f).let { it * it })
                else -> horizon.mix(floor, ((t - 0.62f) / 0.38f))
            }
            for (x in 0 until c.w) set(c, y * c.w + x, col)
        }
    }

    private fun set(c: Canvas, i: Int, col: Rgb) { c.r[i] = col.r; c.g[i] = col.g; c.b[i] = col.b }
    private fun add(c: Canvas, i: Int, col: Rgb, a: Float) {
        c.r[i] += (col.r - c.r[i]) * a; c.g[i] += (col.g - c.g[i]) * a; c.b[i] += (col.b - c.b[i]) * a
    }
    private fun screen(c: Canvas, i: Int, col: Rgb, a: Float) {
        c.r[i] = 1 - (1 - c.r[i]) * (1 - col.r * a); c.g[i] = 1 - (1 - c.g[i]) * (1 - col.g * a); c.b[i] = 1 - (1 - c.b[i]) * (1 - col.b * a)
    }

    private fun radial(c: Canvas, cx: Float, cy: Float, radius: Float, col: Rgb, strength: Float) {
        val rr = radius * max(c.w, c.h)
        for (y in 0 until c.h) for (x in 0 until c.w) {
            val d = sqrt(((x - cx * c.w) * (x - cx * c.w) + (y - cy * c.h) * (y - cy * c.h))) / rr
            val a = exp(-d * d * 2.2f) * strength
            if (a > 0.002f) add(c, y * c.w + x, col, a)
        }
    }

    private fun vignette(c: Canvas, strength: Float) {
        for (y in 0 until c.h) for (x in 0 until c.w) {
            val nx = x / (c.w - 1f) * 2 - 1; val ny = y / (c.h - 1f) * 2 - 1
            val v = 1f - strength * ColorPipeline.smoothstep(0.35f, 1.45f, sqrt(nx * nx + ny * ny))
            val i = y * c.w + x; c.r[i] *= v; c.g[i] *= v; c.b[i] *= v
        }
    }

    private fun hash(x: Int, y: Int, seed: Int): Float {
        var h = x * 374761393 + y * 668265263 + seed * 982451653
        h = (h xor (h ushr 13)) * 1274126177; h = h xor (h ushr 16)
        return (h and 0xFFFF) / 65535f
    }

    private fun valueNoise(x: Float, y: Float, seed: Int): Float {
        val x0 = floor(x).toInt(); val y0 = floor(y).toInt()
        val tx = x - x0; val ty = y - y0
        val sx = tx * tx * (3 - 2 * tx); val sy = ty * ty * (3 - 2 * ty)
        val a = hash(x0, y0, seed); val b = hash(x0 + 1, y0, seed); val c = hash(x0, y0 + 1, seed); val d = hash(x0 + 1, y0 + 1, seed)
        return (a + (b - a) * sx) * (1 - sy) + (c + (d - c) * sx) * sy
    }

    fun fbm(x: Float, y: Float, seed: Int, octaves: Int = 5): Float {
        var sum = 0f; var amp = 0.5f; var f = 1f; var norm = 0f
        repeat(octaves) { sum += valueNoise(x * f, y * f, seed + it * 17) * amp; norm += amp; amp *= 0.5f; f *= 2f }
        return sum / norm
    }

    /** Mottled hand-painted canvas (classic studio muslin). */
    private fun painted(c: Canvas, dark: Rgb, light: Rgb, seed: Int, strength: Float) {
        val scale = 3.2f / max(c.w, c.h)
        for (y in 0 until c.h) for (x in 0 until c.w) {
            val n = fbm(x * scale, y * scale, seed)
            val t = ColorPipeline.smoothstep(0.25f, 0.75f, n)
            add(c, y * c.w + x, dark.mix(light, t), strength)
        }
    }

    private fun haze(c: Canvas, seed: Int, col: Rgb, strength: Float) {
        val scale = 2.2f / max(c.w, c.h)
        for (y in 0 until c.h) for (x in 0 until c.w) {
            val n = fbm(x * scale + 7.3f, y * scale * 1.6f, seed + 99, 4)
            screen(c, y * c.w + x, col, ColorPipeline.smoothstep(0.35f, 0.85f, n) * strength)
        }
    }

    private fun grainy(c: Canvas, rnd: Random, amount: Float) {
        for (i in c.r.indices) { val n = (rnd.nextFloat() - 0.5f) * amount; c.r[i] += n; c.g[i] += n; c.b[i] += n }
    }

    /** Defocused point lights (bokeh discs with soft edges and brighter rims). */
    private fun bokeh(c: Canvas, rnd: Random, count: Int, palette: List<Rgb>, minR: Float, maxR: Float, alpha: Float, yBias: Float = 0.5f) {
        val dim = max(c.w, c.h)
        repeat(count) {
            val rad = (minR + rnd.nextFloat() * (maxR - minR)) * dim
            val cx = rnd.nextFloat() * c.w
            val cy = (yBias + (rnd.nextFloat() - 0.5f) * 1.1f).coerceIn(-0.1f, 1.1f) * c.h
            val col = palette[rnd.nextInt(palette.size)]
            val a = alpha * (0.35f + rnd.nextFloat() * 0.65f)
            val x0 = max(0, (cx - rad).toInt()); val x1 = min(c.w - 1, (cx + rad).toInt())
            val y0 = max(0, (cy - rad).toInt()); val y1 = min(c.h - 1, (cy + rad).toInt())
            for (y in y0..y1) for (x in x0..x1) {
                val d = sqrt((x - cx) * (x - cx) + (y - cy) * (y - cy)) / rad
                if (d >= 1f) continue
                val edge = 1f - ColorPipeline.smoothstep(0.82f, 1f, d)
                val rim = 0.75f + 0.25f * ColorPipeline.smoothstep(0.6f, 0.95f, d)
                screen(c, y * c.w + x, col, a * edge * rim)
            }
        }
    }

    private fun beams(c: Canvas, rnd: Random, count: Int, col: Rgb, strength: Float) {
        repeat(count) {
            val angle = 0.5f + rnd.nextFloat() * 0.35f
            val offset = rnd.nextFloat() * 1.4f - 0.2f
            val width = 0.03f + rnd.nextFloat() * 0.06f
            val nx = cos(angle); val ny = sin(angle)
            for (y in 0 until c.h) for (x in 0 until c.w) {
                val u = x.toFloat() / c.w; val v = y.toFloat() / c.h
                val dist = abs((u - offset) * ny - v * nx)
                val a = exp(-(dist / width) * (dist / width)) * strength * (1f - v * 0.6f)
                if (a > 0.003f) screen(c, y * c.w + x, col, a)
            }
        }
    }

    /** Defocused window grid (office / interior). */
    private fun windows(c: Canvas, rnd: Random, col: Rgb, strength: Float) {
        val mask = FloatArray(c.w * c.h)
        val cols = 4 + rnd.nextInt(3)
        for (k in 0 until cols) {
            val x0 = ((k + 0.15f) / cols * c.w).toInt(); val x1 = ((k + 0.85f) / cols * c.w).toInt()
            val y0 = (0.08f * c.h).toInt(); val y1 = (0.62f * c.h).toInt()
            for (y in y0 until y1) for (x in x0 until min(c.w, x1)) mask[y * c.w + x] = 0.6f + 0.4f * (1f - (y - y0).toFloat() / (y1 - y0))
        }
        val r = max(4, max(c.w, c.h) / 30)
        val blurred = CpuImageProcessor.boxBlur(CpuImageProcessor.boxBlur(mask, c.w, c.h, r), c.w, c.h, r)
        for (i in blurred.indices) if (blurred[i] > 0.005f) screen(c, i, col, blurred[i] * strength)
    }

    private fun folds(c: Canvas, col: Rgb, count: Int, strength: Float) {
        for (y in 0 until c.h) for (x in 0 until c.w) {
            val u = x.toFloat() / c.w
            val s = (sin(u * count * 6.2831f + sin(y.toFloat() / c.h * 3f) * 0.8f) + 1f) / 2f
            add(c, y * c.w + x, col, s * s * strength)
        }
    }

    private fun clouds(c: Canvas, seed: Int) {
        val scale = 2.6f / max(c.w, c.h)
        for (y in 0 until c.h) for (x in 0 until c.w) {
            val n = fbm(x * scale, y * scale * 1.8f, seed)
            screen(c, y * c.w + x, Rgb(1f, 1f, 1f), ColorPipeline.smoothstep(0.5f, 0.8f, n) * 0.85f)
        }
    }

    private fun flow(c: Canvas, seed: Int) {
        val scale = 2.4f / max(c.w, c.h)
        for (y in 0 until c.h) for (x in 0 until c.w) {
            val n = fbm(x * scale, y * scale, seed, 4)
            val m = fbm(x * scale + 3.1f, y * scale + 1.7f, seed + 5, 4)
            val hue = (0.55f + n * 0.6f) % 1f
            val rgb = ColorPipeline.hslToRgb(hue, 0.55f, 0.35f + m * 0.3f)
            set(c, y * c.w + x, Rgb(rgb[0], rgb[1], rgb[2]))
        }
        vignette(c, 0.35f)
    }

    private fun splashes(c: Canvas, rnd: Random) {
        val palette = listOf(Rgb.hex(0xE94F37), Rgb.hex(0x3F88C5), Rgb.hex(0xF6AE2D), Rgb.hex(0x2E933C), Rgb.hex(0x7D3C98))
        val dim = max(c.w, c.h)
        repeat(14) {
            val cx = rnd.nextFloat() * c.w; val cy = rnd.nextFloat() * c.h
            val rad = (0.08f + rnd.nextFloat() * 0.2f) * dim
            val col = palette[rnd.nextInt(palette.size)]
            val seed = rnd.nextInt()
            val x0 = max(0, (cx - rad).toInt()); val x1 = min(c.w - 1, (cx + rad).toInt())
            val y0 = max(0, (cy - rad).toInt()); val y1 = min(c.h - 1, (cy + rad).toInt())
            for (y in y0..y1) for (x in x0..x1) {
                val d = sqrt((x - cx) * (x - cx) + (y - cy) * (y - cy)) / rad
                val wobble = 0.75f + 0.5f * fbm(x * 6f / dim, y * 6f / dim, seed, 3)
                val a = (1f - ColorPipeline.smoothstep(0.55f * wobble, 1f * wobble, d)) * 0.55f
                if (a > 0.01f) add(c, y * c.w + x, col, a)
            }
        }
    }
}
