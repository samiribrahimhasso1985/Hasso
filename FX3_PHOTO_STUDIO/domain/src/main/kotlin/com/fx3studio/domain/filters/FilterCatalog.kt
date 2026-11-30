package com.fx3studio.domain.filters

import com.fx3studio.domain.imaging.Curves
import com.fx3studio.domain.imaging.EditParams
import com.fx3studio.domain.imaging.HslAdjustments
import com.fx3studio.domain.imaging.ToneCurve
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
enum class FilterCategory { PORTRAIT, CINEMATIC, FASHION, FILM, CREATIVE, CUSTOM }

@Serializable
data class FilterPreset(
    val id: String,
    val name: String,
    val category: FilterCategory,
    val params: EditParams,
    val builtIn: Boolean = false,
)

/** Exchange format for importing/exporting presets as JSON files. */
@Serializable
data class FilterPresetBundle(val format: String = FORMAT, val version: Int = 1, val presets: List<FilterPreset>) {
    companion object {
        const val FORMAT = "fx3studio.filters"
        private val json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = false }
        fun encode(presets: List<FilterPreset>): String = json.encodeToString(FilterPresetBundle(presets = presets))
        fun decode(text: String): List<FilterPreset> {
            val bundle = json.decodeFromString<FilterPresetBundle>(text)
            require(bundle.format == FORMAT) { "Not an FX3 Studio filter file" }
            // Imported presets always become editable custom presets.
            return bundle.presets.map { it.copy(builtIn = false, category = if (it.category == FilterCategory.CUSTOM) it.category else it.category) }
        }
    }
}

private fun hsl(sat: List<Float> = HslAdjustments.ZERO, hue: List<Float> = HslAdjustments.ZERO, lum: List<Float> = HslAdjustments.ZERO) =
    HslAdjustments(hue = hue, saturation = sat, luminance = lum)

private fun bands(red: Float = 0f, orange: Float = 0f, yellow: Float = 0f, green: Float = 0f, aqua: Float = 0f, blue: Float = 0f, purple: Float = 0f, magenta: Float = 0f) =
    listOf(red, orange, yellow, green, aqua, blue, purple, magenta)

private val sCurve = ToneCurve.of(0f to 0f, 0.25f to 0.2f, 0.75f to 0.8f, 1f to 1f)
private val strongS = ToneCurve.of(0f to 0f, 0.25f to 0.16f, 0.75f to 0.85f, 1f to 1f)
private val matte = ToneCurve.of(0f to 0.07f, 0.3f to 0.3f, 0.75f to 0.76f, 1f to 0.95f)
private val softShoulder = ToneCurve.of(0f to 0f, 0.5f to 0.52f, 0.85f to 0.9f, 1f to 0.97f)

/** Built-in looks. Every filter is a parameter set processed by the same real pipeline as manual edits. */
object FilterCatalog {
    val builtIn: List<FilterPreset> = listOf(
        // PORTRAIT
        FilterPreset("natural_skin", "Natural Skin", FilterCategory.PORTRAIT, EditParams(
            temperature = 0.06f, vibrance = 0.08f, clarity = -0.12f, highlights = -0.15f, shadows = 0.1f,
            hsl = hsl(sat = bands(orange = -0.08f), lum = bands(orange = 0.08f)))),
        FilterPreset("soft_portrait", "Soft Portrait", FilterCategory.PORTRAIT, EditParams(
            contrast = -0.12f, clarity = -0.25f, highlights = -0.2f, shadows = 0.15f, fade = 0.25f, saturation = -0.06f,
            curves = Curves(master = softShoulder))),
        FilterPreset("studio_beauty", "Studio Beauty", FilterCategory.PORTRAIT, EditParams(
            exposure = 0.15f, clarity = -0.2f, vibrance = 0.12f, highlights = -0.1f, noiseReduction = 0.2f,
            hsl = hsl(sat = bands(red = -0.05f, orange = -0.1f), lum = bands(orange = 0.12f, red = 0.05f)))),
        FilterPreset("warm_portrait", "Warm Portrait", FilterCategory.PORTRAIT, EditParams(
            temperature = 0.22f, tint = 0.04f, vibrance = 0.1f, shadows = 0.1f, splitHighlightHue = 40f, splitHighlightAmount = 0.15f)),
        FilterPreset("clean_portrait", "Clean Portrait", FilterCategory.PORTRAIT, EditParams(
            exposure = 0.1f, contrast = 0.08f, clarity = 0.05f, saturation = -0.04f, highlights = -0.1f, sharpness = 0.2f)),
        // CINEMATIC
        FilterPreset("deep_steel", "Deep Steel", FilterCategory.CINEMATIC, EditParams(
            temperature = -0.2f, saturation = -0.35f, contrast = 0.2f, shadows = -0.1f, clarity = 0.2f,
            splitShadowHue = 210f, splitShadowAmount = 0.35f, curves = Curves(master = sCurve), vignette = -0.25f)),
        FilterPreset("teal_orange", "Teal and Orange", FilterCategory.CINEMATIC, EditParams(
            contrast = 0.15f, splitShadowHue = 185f, splitShadowAmount = 0.45f, splitHighlightHue = 30f, splitHighlightAmount = 0.35f,
            hsl = hsl(hue = bands(green = -0.3f, blue = -0.2f), sat = bands(orange = 0.15f, blue = 0.1f, green = -0.3f)),
            curves = Curves(master = sCurve))),
        FilterPreset("cinematic_blue", "Cinematic Blue", FilterCategory.CINEMATIC, EditParams(
            temperature = -0.3f, tint = 0.05f, contrast = 0.12f, saturation = -0.1f, splitShadowHue = 220f, splitShadowAmount = 0.3f,
            fade = 0.15f)),
        FilterPreset("moody_cinema", "Moody Cinema", FilterCategory.CINEMATIC, EditParams(
            exposure = -0.25f, contrast = 0.2f, saturation = -0.25f, highlights = -0.3f, shadows = -0.05f, fade = 0.2f,
            splitShadowHue = 195f, splitShadowAmount = 0.25f, vignette = -0.35f, curves = Curves(master = matte))),
        FilterPreset("dark_drama", "Dark Drama", FilterCategory.CINEMATIC, EditParams(
            exposure = -0.35f, contrast = 0.35f, clarity = 0.35f, saturation = -0.3f, highlights = -0.25f,
            vignette = -0.5f, curves = Curves(master = strongS))),
        // FASHION
        FilterPreset("luxury", "Luxury", FilterCategory.FASHION, EditParams(
            contrast = 0.15f, temperature = 0.08f, saturation = -0.12f, clarity = 0.1f, splitHighlightHue = 45f,
            splitHighlightAmount = 0.2f, splitShadowHue = 25f, splitShadowAmount = 0.1f, curves = Curves(master = sCurve))),
        FilterPreset("editorial", "Editorial", FilterCategory.FASHION, EditParams(
            contrast = 0.1f, saturation = -0.2f, clarity = 0.15f, highlights = -0.15f, fade = 0.12f, sharpness = 0.25f)),
        FilterPreset("fashion_contrast", "Fashion Contrast", FilterCategory.FASHION, EditParams(
            contrast = 0.4f, clarity = 0.25f, vibrance = 0.15f, sharpness = 0.3f, curves = Curves(master = strongS))),
        FilterPreset("soft_fashion", "Soft Fashion", FilterCategory.FASHION, EditParams(
            exposure = 0.2f, contrast = -0.15f, saturation = -0.15f, fade = 0.3f, tint = 0.06f, clarity = -0.1f)),
        // FILM
        FilterPreset("vintage_film", "Vintage Film", FilterCategory.FILM, EditParams(
            temperature = 0.15f, saturation = -0.2f, fade = 0.4f, grain = 0.25f, vignette = -0.2f,
            splitShadowHue = 160f, splitShadowAmount = 0.15f, curves = Curves(master = matte,
                blue = ToneCurve.of(0f to 0.08f, 1f to 0.92f)))),
        FilterPreset("analog", "Analog", FilterCategory.FILM, EditParams(
            contrast = 0.1f, saturation = -0.1f, grain = 0.3f, fade = 0.15f, temperature = 0.06f,
            curves = Curves(red = ToneCurve.of(0f to 0.03f, 0.5f to 0.52f, 1f to 1f), green = ToneCurve.of(0f to 0.02f, 1f to 0.98f)))),
        FilterPreset("film_grain", "Film Grain", FilterCategory.FILM, EditParams(grain = 0.55f, contrast = 0.08f, fade = 0.08f)),
        FilterPreset("classic_film", "Classic Film", FilterCategory.FILM, EditParams(
            contrast = 0.15f, saturation = -0.08f, temperature = 0.05f, grain = 0.18f,
            hsl = hsl(hue = bands(green = -0.15f), sat = bands(green = -0.25f, blue = -0.1f)), curves = Curves(master = sCurve))),
        // CREATIVE
        FilterPreset("black_white", "Black and White", FilterCategory.CREATIVE, EditParams(monochrome = true, contrast = 0.12f)),
        FilterPreset("high_contrast", "High Contrast", FilterCategory.CREATIVE, EditParams(
            contrast = 0.55f, clarity = 0.3f, curves = Curves(master = strongS))),
        FilterPreset("dramatic", "Dramatic", FilterCategory.CREATIVE, EditParams(
            contrast = 0.35f, clarity = 0.5f, highlights = -0.4f, shadows = 0.3f, saturation = -0.15f, vignette = -0.4f)),
        FilterPreset("artistic", "Artistic", FilterCategory.CREATIVE, EditParams(
            saturation = 0.25f, splitShadowHue = 270f, splitShadowAmount = 0.35f, splitHighlightHue = 50f, splitHighlightAmount = 0.3f,
            fade = 0.2f, hsl = hsl(hue = bands(blue = 0.3f, aqua = 0.2f)))),
    ).map { it.copy(builtIn = true) }

    private val byId = builtIn.associateBy { it.id }
    fun find(id: String): FilterPreset? = byId[id]
    fun byCategory(c: FilterCategory) = builtIn.filter { it.category == c }
}
