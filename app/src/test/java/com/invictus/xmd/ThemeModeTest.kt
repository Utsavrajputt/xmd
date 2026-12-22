package com.invictus.xmd

import com.invictus.xmd.preferences.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ThemeModeTest {
    @Test
    fun keys_map_back_to_their_mode() {
        Settings.ThemeMode.entries.forEach { assertEquals(it, Settings.ThemeMode.fromKey(it.key)) }
    }

    @Test
    fun unknown_or_missing_key_is_not_a_mode() {
        assertNull(Settings.ThemeMode.fromKey(null))
        assertNull(Settings.ThemeMode.fromKey("auto"))
    }
}
