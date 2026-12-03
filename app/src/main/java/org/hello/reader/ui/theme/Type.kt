package org.hello.reader.ui.theme

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import androidx.annotation.FontRes
import androidx.compose.material3.Typography
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.AndroidFont
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontLoadingStrategy
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.core.content.res.ResourcesCompat
import androidx.compose.ui.unit.sp
import org.hello.reader.R

/** Serif for book titles, screen titles and reading. */
val Literata = FontFamily(
    Font(R.font.literata_regular, FontWeight.Normal),
    Font(R.font.literata_italic, FontWeight.Normal, FontStyle.Italic),
    Font(R.font.literata_medium, FontWeight.Medium),
    Font(R.font.literata_semibold, FontWeight.SemiBold),
    Font(R.font.literata_bold, FontWeight.Bold),
    Font(R.font.literata_bold_italic, FontWeight.Bold, FontStyle.Italic),
)

/** Sans for every control, label and piece of metadata. */
val Inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
)

val AtkinsonHyperlegible = FontFamily(
    Font(R.font.atkinson_regular, FontWeight.Normal),
    Font(R.font.atkinson_italic, FontWeight.Normal, FontStyle.Italic),
    Font(R.font.atkinson_bold, FontWeight.Bold),
)

val OpenDyslexic = FontFamily(
    Font(R.font.opendyslexic_regular, FontWeight.Normal),
    Font(R.font.opendyslexic_bold, FontWeight.Bold),
)

/**
 * A variable font at the four weights the Boldness setting uses. The weight axis is always set
 * explicitly: several of these files default to Thin or Light.
 */
@OptIn(ExperimentalTextApi::class)
private fun variableFamily(@FontRes resId: Int, vararg axes: FontVariation.Setting) = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold).map { weight ->
        VariableResourceFont(resId, weight, listOf(FontVariation.weight(weight.weight), *axes))
    },
)

/**
 * Used instead of `Font(resId, variationSettings = ...)`, which applies the axes through one shared
 * [Paint]. A Paint ignores a settings string equal to its last one, so every font after the first
 * at a given weight kept its file default. Each load here gets its own Paint.
 */
@OptIn(ExperimentalTextApi::class)
private data class VariableResourceFont(
    @FontRes val resId: Int,
    override val weight: FontWeight,
    val axes: List<FontVariation.Setting>,
) : AndroidFont(FontLoadingStrategy.Blocking, VariableResourceLoader, FontVariation.Settings(*axes.toTypedArray())) {
    override val style: FontStyle = FontStyle.Normal
}

@OptIn(ExperimentalTextApi::class)
private object VariableResourceLoader : AndroidFont.TypefaceLoader {
    override fun loadBlocking(context: Context, font: AndroidFont): Typeface? {
        val variable = font as VariableResourceFont
        val base = ResourcesCompat.getFont(context, variable.resId) ?: return null
        return Paint().apply {
            typeface = base
            // None of the axes used here (wght, ROND) are density dependent.
            fontVariationSettings = variable.axes.joinToString { "'${it.axisName}' ${it.toVariationValue(null)}" }
        }.typeface
    }

    override suspend fun awaitLoad(context: Context, font: AndroidFont): Typeface? = loadBlocking(context, font)
}

val GoogleSansFlex = variableFamily(R.font.google_sans_flex)
val Figtree = variableFamily(R.font.figtree)
val Nunito = variableFamily(R.font.nunito)
val Quicksand = variableFamily(R.font.quicksand)
val Lexend = variableFamily(R.font.lexend)
val Lora = variableFamily(R.font.lora)
val SourceSerif = variableFamily(R.font.source_serif_4)
val EbGaramond = variableFamily(R.font.eb_garamond)
val CrimsonPro = variableFamily(R.font.crimson_pro)
val Newsreader = variableFamily(R.font.newsreader)
val Bitter = variableFamily(R.font.bitter)

/** Google Sans Flex with fully rounded terminals, for the reader's Aa sheet. */
@OptIn(ExperimentalTextApi::class)
private val GoogleSansRounded = variableFamily(R.font.google_sans_flex, FontVariation.Setting("ROND", 100f))

private fun inter(size: Int, line: Int, weight: FontWeight, tracking: Double = 0.0) = TextStyle(
    fontFamily = Inter,
    fontWeight = weight,
    fontSize = size.sp,
    lineHeight = line.sp,
    letterSpacing = tracking.em,
)

private fun literata(size: Int, line: Int, weight: FontWeight = FontWeight.SemiBold) = TextStyle(
    fontFamily = Literata,
    fontWeight = weight,
    fontSize = size.sp,
    lineHeight = line.sp,
    letterSpacing = (-0.01).em,
)

/**
 * Display and headline roles are Literata (screen titles, book titles); title, body and
 * label roles are Inter. `titleLarge` stays serif because it names books on detail screens.
 */
val HelloTypography = Typography(
    displayLarge = literata(44, 52),
    displayMedium = literata(36, 44),
    displaySmall = literata(32, 40),
    headlineLarge = literata(28, 36),
    headlineMedium = literata(24, 30),
    headlineSmall = literata(20, 26),
    titleLarge = literata(22, 28),
    titleMedium = inter(15, 20, FontWeight.SemiBold),
    titleSmall = inter(14, 20, FontWeight.SemiBold),
    bodyLarge = inter(16, 24, FontWeight.Normal),
    bodyMedium = inter(14, 20, FontWeight.Normal),
    bodySmall = inter(12, 16, FontWeight.Normal),
    labelLarge = inter(14, 20, FontWeight.Medium),
    labelMedium = inter(12, 16, FontWeight.Medium),
    labelSmall = inter(11, 14, FontWeight.Medium, tracking = 0.01),
)

/** [HelloTypography] with the sans roles in rounded Google Sans Flex. */
val AaSheetTypography = HelloTypography.copy(
    titleMedium = HelloTypography.titleMedium.copy(fontFamily = GoogleSansRounded),
    titleSmall = HelloTypography.titleSmall.copy(fontFamily = GoogleSansRounded),
    bodyLarge = HelloTypography.bodyLarge.copy(fontFamily = GoogleSansRounded),
    bodyMedium = HelloTypography.bodyMedium.copy(fontFamily = GoogleSansRounded),
    bodySmall = HelloTypography.bodySmall.copy(fontFamily = GoogleSansRounded),
    labelLarge = HelloTypography.labelLarge.copy(fontFamily = GoogleSansRounded),
    labelMedium = HelloTypography.labelMedium.copy(fontFamily = GoogleSansRounded),
    labelSmall = HelloTypography.labelSmall.copy(fontFamily = GoogleSansRounded),
)
