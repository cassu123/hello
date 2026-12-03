package org.hello.reader.ui.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.hello.reader.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Compares what Compose resolves with the same file built directly by the platform. Several of
 * these fonts default to Thin or Light, so a dropped weight axis makes a book unreadable.
 */
@RunWith(AndroidJUnit4::class)
class VariableFontWeightTest {

    @Test
    fun everyBundledVariableFontRendersAtTheRequestedWeight() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fonts = listOf(
            Triple("Bitter", Bitter, R.font.bitter),
            Triple("Figtree", Figtree, R.font.figtree),
            Triple("Nunito", Nunito, R.font.nunito),
            Triple("Quicksand", Quicksand, R.font.quicksand),
            Triple("GoogleSansFlex", GoogleSansFlex, R.font.google_sans_flex),
            Triple("Lexend", Lexend, R.font.lexend),
            Triple("Lora", Lora, R.font.lora),
            Triple("SourceSerif", SourceSerif, R.font.source_serif_4),
            Triple("EbGaramond", EbGaramond, R.font.eb_garamond),
            Triple("CrimsonPro", CrimsonPro, R.font.crimson_pro),
            Triple("Newsreader", Newsreader, R.font.newsreader),
        )
        val wrong = mutableListOf<String>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val resolver = createFontFamilyResolver(context)
            // Same weight for font after font: the order the Font tab loads them in.
            for (weight in listOf(400, 500, 600, 700)) {
                for ((name, family: FontFamily, resId) in fonts) {
                    val file = File(context.cacheDir, "font-under-test-$resId.ttf")
                    context.resources.openRawResource(resId).use { input -> file.outputStream().use { input.copyTo(it) } }
                    val expected = Typeface.Builder(file).setFontVariationSettings("'wght' $weight").build()
                    val actual = resolver.resolve(family, FontWeight(weight)).value as Typeface
                    if (!render(expected).sameAs(render(actual))) wrong += "$name $weight"
                    file.delete()
                }
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    private fun render(face: Typeface): Bitmap =
        Bitmap.createBitmap(700, 120, Bitmap.Config.ARGB_8888).also { bitmap ->
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = face
                textSize = 64f
            }
            Canvas(bitmap).drawText("Aa quiet tide", 8f, 84f, paint)
        }
}
