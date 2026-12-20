package com.invictus.xmd.share

import com.invictus.xmd.share.server.ShareHttp
import com.invictus.xmd.share.server.ShareLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareLinksTest {

    private var now = 1_000_000L
    private val links = ShareLinks(clock = { now })

    @Test fun token_is_random_url_safe_and_resolves() {
        val a = links.create("Videos/a.mkv", "a.mkv", false, 3600)
        assertTrue(Regex("^[A-Za-z0-9_-]{32}$").matches(a.token))
        assertEquals("Videos/a.mkv", links.resolve(a.token)?.path)
        assertNull(links.resolve("nope"))
        assertEquals(1, links.links.value.size)
    }

    @Test fun expired_link_stops_working_and_leaves_the_list() {
        val a = links.create("a", "a", false, 3600)
        now += 3_600_000L + 1
        assertNull(links.resolve(a.token))
        assertTrue(links.links.value.isEmpty())
    }

    @Test fun ttl_is_clamped() {
        val short = links.create("x", "x", false, 1)
        val long = links.create("y", "y", true, 99L * 24 * 3600)
        assertEquals(ShareLinks.MIN_TTL_SEC * 1000, short.expiresAt - now)
        assertEquals(ShareLinks.MAX_TTL_SEC * 1000, long.expiresAt - now)
        assertTrue(links.resolve(long.token)?.isDir == true)
    }

    @Test fun revoke_and_clear() {
        val a = links.create("a", "a", false, 600)
        val b = links.create("b", "b", false, 600)
        links.revoke(a.token)
        assertNull(links.resolve(a.token))
        assertNotNull(links.resolve(b.token))
        links.clear()
        assertTrue(links.links.value.isEmpty())
        assertNull(links.resolve(b.token))
    }

    @Test fun tokens_are_unique_and_the_list_is_capped() {
        val first = links.create("first", "first", false, 600)
        val tokens = (1..150).map { links.create("p$it", "n", false, 600).token }
        assertEquals(150, tokens.toSet().size)
        assertEquals(100, links.links.value.size)
        assertNull(links.resolve(first.token)) // oldest evicted
    }

    @Test fun only_the_exact_single_token_path_skips_the_password() {
        val tok = "AbCdEfGhIjKlMnOpQrStUvWxYz012345"
        assertTrue(ShareHttp.isShareLinkPath("/_s/$tok"))
        assertTrue(ShareHttp.isShareLinkPath("/_s/AbCdEfGhIj-lMnOpQrSt_vWxYz012345"))
        for (bad in listOf(
            "/s/$tok", "/_s/$tok/extra", "/_s/../$tok", "/_s/$tok/..", "/_s/abc",
            "/_s/file.txt0123456789abcdef", "/_s/", "/_s", "/_s/$tok/", "/s/secret/file.txt",
        )) {
            assertFalse("should not match: $bad", ShareHttp.isShareLinkPath(bad))
        }
    }
}
