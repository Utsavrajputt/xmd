package com.invictus.xmd.domain.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CookieTextTest {
    private val login = CookieEntry(".youtube.com", "/", true, true, 2_000_000_000L, "__Secure-3PSID", "a=b")
    private val session = CookieEntry("m.youtube.com", "/", false, false, 0L, "s", "")

    @Test
    fun writtenCookiesParseBack() {
        assertEquals(listOf(login, session), CookieText.parse(CookieText.write(listOf(login, session)), 1_000L))
    }

    @Test
    fun expiredAndBrokenLinesAreSkipped() {
        val text = "# comment\n.a.com\tTRUE\t/\tFALSE\t10\told\t1\nnot a cookie\n"
        assertTrue(CookieText.parse(text, 1_000L).isEmpty())
    }

    @Test
    fun matchesHostFollowsDomainCookieRules() {
        assertTrue(CookieText.matchesHost(".youtube.com", "m.youtube.com"))
        assertTrue(CookieText.matchesHost("m.youtube.com", "m.youtube.com"))
        assertFalse(CookieText.matchesHost("youtube.com", "m.youtube.com"))
        assertFalse(CookieText.matchesHost(".tube.com", "youtube.com"))
    }

    @Test
    fun hostOnlyCookieGetsNoDomainAttribute() {
        assertFalse(CookieText.toSetCookie(session).second.contains("Domain="))
        val (url, header) = CookieText.toSetCookie(login)
        assertEquals("https://youtube.com/", url)
        assertTrue(header.contains("Domain=.youtube.com") && header.contains("SameSite=None"))
    }
}
