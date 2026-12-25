package ai.antigem.ui.components

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Test

class CodeBlockFontTuningTest {
    @Test
    fun noTuningPreservesExistingCodeDefaultsAndMonoFamily() {
        val inline = tunedCodeTextStyle(
            tuning = null,
            family = FontFamily.Monospace,
            fontSize = 12.5.sp,
            lineHeight = 19.sp
        )
        assertEquals(12.5.sp, inline.fontSize)
        assertEquals(19.sp, inline.lineHeight)
        assertEquals(FontFamily.Monospace, inline.fontFamily)

        val fullscreen = tunedCodeTextStyle(
            tuning = null,
            family = FontFamily.Monospace,
            fontSize = 12.5.sp,
            lineHeight = 20.sp
        )
        assertEquals(12.5.sp, fullscreen.fontSize)
        assertEquals(20.sp, fullscreen.lineHeight)
        assertEquals(FontFamily.Monospace, fullscreen.fontFamily)
    }
}
