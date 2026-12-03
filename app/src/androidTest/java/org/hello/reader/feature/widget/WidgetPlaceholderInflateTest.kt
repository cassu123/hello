package org.hello.reader.feature.widget

import android.content.Context
import android.view.LayoutInflater
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.hello.reader.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class WidgetPlaceholderInflateTest {

    @Test
    fun widgetPlaceholderInflatesWithNonNullBackgroundAnd36dpCompoundDrawable() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val inflater = LayoutInflater.from(context)
        val view = inflater.inflate(R.layout.widget_downloaded_books_placeholder, null)

        assertNotNull("Inflated placeholder view must not be null", view)
        val textView = view as? TextView
        assertNotNull("Root view must be TextView", textView)
        val nonNullTextView = checkNotNull(textView)

        // Verify background is non-null
        val bg = nonNullTextView.background
        assertNotNull("TextView background must not be null (must have white background)", bg)

        // Verify compound drawables: [left, top, right, bottom]
        val drawables = nonNullTextView.compoundDrawables
        val topDrawable = drawables[1]
        assertNotNull("Compound drawableTop must not be null", topDrawable)
        val nonNullTopDrawable = checkNotNull(topDrawable)

        val density = context.resources.displayMetrics.density
        val expectedPx = (36f * density).roundToInt()
        assertEquals(
            "Compound drawable intrinsic width must match 36dp in pixels",
            expectedPx,
            nonNullTopDrawable.intrinsicWidth,
        )
        assertEquals(
            "Compound drawable intrinsic height must match 36dp in pixels",
            expectedPx,
            nonNullTopDrawable.intrinsicHeight,
        )
    }
}
