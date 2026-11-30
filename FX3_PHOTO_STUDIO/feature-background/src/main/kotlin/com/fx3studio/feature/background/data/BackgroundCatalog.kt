package com.fx3studio.feature.background.data

import com.fx3studio.domain.background.BackdropRenderer
import com.fx3studio.domain.background.BackgroundCategory
import com.fx3studio.feature.background.domain.BackgroundOption
import com.fx3studio.feature.background.domain.BackgroundSource

/** Built-in categorised backgrounds (rendered procedurally by [BackdropRenderer]). */
object BackgroundCatalog {
    val defaultBackgrounds: List<BackgroundOption> = BackdropRenderer.CATALOG.map {
        BackgroundOption(it.id, mapOf("en" to it.nameEn, "ar" to it.nameAr, "de" to it.nameDe), it.category, BackgroundSource.BUILT_IN)
    }

    val categories: List<BackgroundCategory> = BackgroundCategory.entries

    fun categoryLabel(c: BackgroundCategory, language: String): String {
        val labels = when (c) {
            BackgroundCategory.PROFESSIONAL_STUDIO -> Triple("Professional Studio", "استوديو احترافي", "Profi-Studio")
            BackgroundCategory.WHITE_GREY_STUDIO -> Triple("White & Grey Studio", "استوديو أبيض ورمادي", "Weiß & Grau")
            BackgroundCategory.LUXURY -> Triple("Luxury", "فاخر", "Luxus")
            BackgroundCategory.CINEMATIC -> Triple("Cinematic", "سينمائي", "Filmisch")
            BackgroundCategory.NATURE -> Triple("Nature", "طبيعة", "Natur")
            BackgroundCategory.FAMILY -> Triple("Family", "عائلي", "Familie")
            BackgroundCategory.CHILDREN -> Triple("Children", "أطفال", "Kinder")
            BackgroundCategory.CORPORATE -> Triple("Corporate", "شركات وأعمال", "Business")
            BackgroundCategory.FASHION -> Triple("Fashion", "أزياء وموضة", "Mode")
            BackgroundCategory.VINTAGE -> Triple("Vintage", "كلاسيكي", "Vintage")
            BackgroundCategory.ARTISTIC -> Triple("Artistic", "فني", "Künstlerisch")
            BackgroundCategory.AI_GENERATED -> Triple("AI Generated", "مولّدة بالذكاء الاصطناعي", "KI-generiert")
        }
        return when (language) { "ar" -> labels.second; "de" -> labels.third; else -> labels.first }
    }
}
