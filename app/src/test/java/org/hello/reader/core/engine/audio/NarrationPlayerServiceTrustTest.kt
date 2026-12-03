package org.hello.reader.core.engine.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NarrationPlayerServiceTrustTest {

    private fun trusted(
        pkg: String = "com.random.app",
        notification: Boolean = false,
        automotive: Boolean = false,
        companion: Boolean = false,
        system: Boolean = false,
    ) = MediaControllerTrust.isTrusted(
        ownPackage = "song.hello.reader",
        controllerPackage = pkg,
        isMediaNotification = notification,
        isAutomotive = automotive,
        isAutoCompanion = companion,
        isSystemTrusted = system,
    )

    @Test
    fun `each trusted signal alone grants trust`() {
        assertTrue(trusted(pkg = "song.hello.reader"))
        assertTrue(trusted(notification = true))
        assertTrue(trusted(automotive = true))
        assertTrue(trusted(companion = true))
        assertTrue(trusted(pkg = "com.android.bluetooth", system = true))
    }

    @Test
    fun `an ordinary third-party app is untrusted, even with an auto-like package name`() {
        assertFalse(trusted())
        assertFalse(trusted(pkg = "com.google.android.projection.gearhead.fake"))
        assertFalse(trusted(pkg = "song.hello.reader.evil"))
    }
}
