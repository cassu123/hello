package org.hello.reader.core.engine.audio

import org.hello.reader.core.engine.audio.MediaControllerTrust.MediaRequest
import org.junit.Assert.assertEquals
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

    @Test
    fun `a trusted controller can start a library book or a search`() {
        assertEquals(MediaRequest.Book("b18e-42"), MediaControllerTrust.classify("book:b18e-42", null, trusted = true))
        assertEquals(MediaRequest.Search("dune"), MediaControllerTrust.classify("", "dune", trusted = true))
        // An empty query is a valid search ("play something"): it resumes continue-listening.
        assertEquals(MediaRequest.Search(""), MediaControllerTrust.classify("", "", trusted = true))
    }

    @Test
    fun `an untrusted controller cannot start a library book or a search`() {
        assertEquals(MediaRequest.Refused, MediaControllerTrust.classify("book:b18e-42", null, trusted = false))
        assertEquals(MediaRequest.Refused, MediaControllerTrust.classify("book:", null, trusted = false))
        assertEquals(MediaRequest.Refused, MediaControllerTrust.classify("", "dune", trusted = false))
    }

    @Test
    fun `other requests pass through whatever the trust`() {
        for (trusted in listOf(true, false)) {
            assertEquals(MediaRequest.PassThrough, MediaControllerTrust.classify(null, null, trusted))
            assertEquals(MediaRequest.PassThrough, MediaControllerTrust.classify(null, "dune", trusted))
            assertEquals(MediaRequest.PassThrough, MediaControllerTrust.classify("", null, trusted))
            assertEquals(MediaRequest.PassThrough, MediaControllerTrust.classify("recent", null, trusted))
            // A search query on an item that already names something isn't play-from-search.
            assertEquals(MediaRequest.PassThrough, MediaControllerTrust.classify("recent", "dune", trusted))
        }
    }
}
