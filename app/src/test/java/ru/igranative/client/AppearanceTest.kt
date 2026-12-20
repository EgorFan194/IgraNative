package ru.igranative.client

import org.junit.Assert.*
import org.junit.Test

class AppearanceTest {
    @Test fun settingsRoundTrip() {
        val settings = AppearanceSettings(CustomPalette(0xFF00AA, 0x101010, 0x202020),
            CustomPalette(0xBB0044, 0xFFFFFF, 0xEEEEEE), 65, 24)
        assertEquals(settings, AppearanceSettings.decode(settings.encode()))
        assertEquals(AppearanceSettings(), AppearanceSettings.decode(AppearanceSettings().encode()))
    }
    @Test fun corruptSettingsUseSafeDefaults() {
        assertEquals(AppearanceSettings(), AppearanceSettings.decode("broken"))
        val settings = AppearanceSettings.decode("-1,0,1||999|-5")
        assertNull(settings.dark)
        assertNull(settings.light)
        assertEquals(85, settings.opacity)
        assertEquals(4, settings.blur)
    }
    @Test fun hexInputValidation() {
        assertEquals(0xAB12CD, parseHexColor("#ab12cd") ?: -1)
        assertEquals(0, parseHexColor("000000") ?: -1)
        assertNull(parseHexColor("#123"))
        assertNull(parseHexColor("#12345678"))
        assertNull(parseHexColor("ZZZZZZ"))
    }
    @Test fun independentThemes() {
        val light = CustomPalette(1, 2, 3)
        val dark = CustomPalette(4, 5, 6)
        val settings = AppearanceSettings().withPalette(false, light).withPalette(true, dark)
        assertEquals(light, settings.palette(false))
        assertEquals(dark, settings.palette(true))
        assertEquals(light, settings.withPalette(true, null).palette(false))
    }
}
