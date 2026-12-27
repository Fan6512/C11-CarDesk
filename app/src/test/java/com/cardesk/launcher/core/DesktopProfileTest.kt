package com.cardesk.launcher.core

import org.junit.Assert.*
import org.junit.Test

class DesktopProfileTest {
    @Test
    fun transfersOnlyCanonicalLayoutsWithVisibleActiveCards() {
        val profile = DesktopProfile(CardLayout.DEFAULT.reversed(), 0, 100, 48)
        val raw = profile.encode()
        assertEquals(profile, DesktopProfile.decode(raw))
        val removedOnly = profile.layout.map { it.copy(visible = it.id in CardLayout.REMOVED) }
        for (bad in listOf(
            raw.replace("C11-v1", "C11-v2"), raw + "|account", raw + ",", raw.take(13),
            raw.replace("|0|", "|-1|"), raw.replace("|100|", "|101|"), raw.replace("|48|", "|49|"),
            profile.copy(layout = removedOnly).encode(), profile.copy(layout = profile.layout.drop(1)).encode(),
            raw + ",music:AUTO:1", raw + ",trip2:AUTO:1", raw + "x".repeat(512),
        )) assertNull(bad.take(60), DesktopProfile.decode(bad))
    }
}
