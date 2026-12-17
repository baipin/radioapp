
package com.baipon.radio

import com.baipon.radio.ui.theme.formatAccentColor
import com.baipon.radio.ui.theme.parseAccentColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RadioPaletteTest {
    @Test
    fun parsesOpaqueAccentWithOrWithoutHash() {
        val accent = 0xFF25815E.toInt()
        assertEquals(accent, parseAccentColor(" #25815e "))
        assertEquals(accent, parseAccentColor("25815E"))
        assertEquals("#25815E", formatAccentColor(accent))
    }

    @Test
    fun rejectsPartialAlphaAndNonHexInput() {
        assertNull(parseAccentColor("#325"))
        assertNull(parseAccentColor("0025815E"))
        assertNull(parseAccentColor("ZZ3333"))
        assertNull(parseAccentColor("+12345"))
    }
}
