
package com.baipon.radio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WebCatalogTest {
    @Test
    fun followsVersionedDirectoryAndSameOriginStylesheet() {
        val html = """
            <link href="/css/theme.css" rel="stylesheet">
            <link rel="stylesheet" href="https://example.org/foreign.css">
            <script src="js/radio.js?v=15"></script>
        """.trimIndent()
        assertEquals("https://radio.baipon.com/js/radio.js?v=15", WebCatalog.directory(html))
        assertEquals(listOf("https://radio.baipon.com/css/theme.css"), WebCatalog.stylesheets(html))
    }

    @Test
    fun followsLatestBodyBackgroundButNotOtherSelectorsOrOrigins() {
        val css = """
            body::before { background: url('../img/winter.jpg') center/cover }
            .player { background-image: url('../img/icon.png') }
            body:before { background-image: url("../img/spring.jpg"); }
        """.trimIndent()
        assertEquals("https://radio.baipon.com/img/spring.jpg",
            WebCatalog.background(css, "https://radio.baipon.com/css/theme.css"))
        assertNull(WebCatalog.background("""body::before { background: url('https://example.org/a.png') }"""))
    }
}
