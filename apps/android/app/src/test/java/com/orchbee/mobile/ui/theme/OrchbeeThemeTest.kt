package com.orchbee.mobile.ui.theme

import androidx.compose.ui.graphics.Color
import com.orchbee.mobile.protocol.Status
import org.junit.Assert.*
import org.junit.Test

class OrchbeeThemeTest {
    @Test fun systemFollowsDeviceAndExplicitChoicesPersistAcrossSystemChanges() {
        assertEquals(Appearance.ORCHBEE_DARK, Appearance.SYSTEM.resolve(true))
        assertEquals(Appearance.ORCHBEE_LIGHT, Appearance.SYSTEM.resolve(false))
        for (choice in Appearance.entries - Appearance.SYSTEM) {
            assertEquals(choice, choice.resolve(true))
            assertEquals(choice, choice.resolve(false))
        }
    }

    @Test fun palettesMatchTerminalAndMaterialSurfaces() {
        val dark = OrchbeeColors(Appearance.ORCHBEE_DARK)
        val light = OrchbeeColors(Appearance.ORCHBEE_LIGHT)
        val onyx = OrchbeeColors(Appearance.ONYX)
        assertEquals(Color(0xFF1E1E1E), dark.scheme.surface)
        assertEquals(Color(0xFFFCFCFC), light.scheme.surface)
        assertEquals(Color.Black, onyx.surfaceSubtle)
        assertEquals(Color(0xFF0A0A0A), onyx.scheme.surface)
        assertEquals(Color(0xFFFFD236), dark.brandAccent)
        assertEquals(Color(0xFFFCBB00), light.brandAccent)
        assertEquals(Color(0xFFFEBC2E), dark.status(Status.blocked))
        assertEquals(Color(0xFFE1423E), light.status(Status.error))
        for (status in Status.entries) assertEquals(dark.status(status), onyx.status(status))
    }
}
