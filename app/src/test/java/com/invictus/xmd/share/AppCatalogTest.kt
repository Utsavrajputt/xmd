package com.invictus.xmd.share

import android.content.pm.ApplicationInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppCatalogTest {
    @Test
    fun user_apps_and_updated_system_apps_are_shared_but_plain_system_apps_are_not() {
        assertTrue(AppCatalog.isShareable(0))
        assertFalse(AppCatalog.isShareable(ApplicationInfo.FLAG_SYSTEM))
        assertTrue(AppCatalog.isShareable(ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP))
    }

    @Test
    fun download_name_has_version_and_the_right_extension() {
        assertEquals("Telegram-10.2.1.apk", AppCatalog.downloadName("Telegram", "10.2.1", split = false))
        assertEquals("Telegram-10.2.1.zip", AppCatalog.downloadName("Telegram", "10.2.1", split = true))
        assertEquals("Maps.apk", AppCatalog.downloadName("Maps", "", split = false))
    }

    @Test
    fun download_name_drops_characters_that_break_file_names() {
        assertEquals("A_B_C-1_0.apk", AppCatalog.downloadName("A/B:C", "1 0", split = false))
        assertEquals("app.apk", AppCatalog.downloadName("   ", "", split = false))
    }

    @Test
    fun apps_are_sorted_a_to_z_ignoring_case() {
        fun e(name: String, pkg: String) = AppCatalog.Entry(pkg, name, "1", 1L, 0, 0L)
        val sorted = AppCatalog.sortByName(listOf(e("zeta", "z"), e("Beta", "b2"), e("alpha", "a"), e("beta", "b1")))
        assertEquals(listOf("a", "b1", "b2", "z"), sorted.map { it.pkg })
    }
}
