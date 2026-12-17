
package com.baipon.radio

import org.junit.Assert.assertEquals
import org.junit.Test

class RadioMetadataTest {
    @Test
    fun supportsMissingTracksWithoutShowingNull() {
        assertEquals("", metadataText(null))
        assertEquals("", metadataText(Any()))
        assertEquals("", metadataText(" null "))
        assertEquals("Grace Jones — La vie en rose", metadataText(" Grace Jones — La vie en rose "))
    }
}
