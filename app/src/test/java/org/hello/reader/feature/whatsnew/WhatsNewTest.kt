package org.hello.reader.feature.whatsnew

import org.hello.reader.testing.InMemorySharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatsNewTest {

    // --- shouldShowWhatsNew Decision Function Tests ---

    @Test
    fun shouldShowWhatsNew_onUpgrade_returnsTrue() {
        val show = shouldShowWhatsNew(
            currentCode = 3,
            lastSeenCode = 2,
            isFreshInstall = false,
            hasNotes = true,
        )
        assertTrue("Upgrading from seen version 2 to 3 with notes should show sheet", show)
    }

    @Test
    fun shouldShowWhatsNew_onUpgradeTrap_nullLastSeenNonFresh_returnsTrue() {
        // Upgrade trap: 1.0.1 users have no lastSeenCode stored, but firstInstallTime != lastUpdateTime
        val show = shouldShowWhatsNew(
            currentCode = 3,
            lastSeenCode = null,
            isFreshInstall = false,
            hasNotes = true,
        )
        assertTrue("Upgrader from 1.0.1 with null lastSeen and notes must see sheet once", show)
    }

    @Test
    fun shouldShowWhatsNew_onSameVersion_returnsFalse() {
        val show = shouldShowWhatsNew(
            currentCode = 3,
            lastSeenCode = 3,
            isFreshInstall = false,
            hasNotes = true,
        )
        assertFalse("Same version already seen should not show sheet", show)
    }

    @Test
    fun shouldShowWhatsNew_onFreshInstall_returnsFalse() {
        val show = shouldShowWhatsNew(
            currentCode = 3,
            lastSeenCode = null,
            isFreshInstall = true,
            hasNotes = true,
        )
        assertFalse("Fresh install should see nothing", show)
    }

    @Test
    fun shouldShowWhatsNew_whenNoNotesForCurrentVersion_returnsFalse() {
        val show = shouldShowWhatsNew(
            currentCode = 2,
            lastSeenCode = 1,
            isFreshInstall = false,
            hasNotes = false,
        )
        assertFalse("No notes for current version should show nothing", show)
    }

    @Test
    fun shouldShowWhatsNew_onDowngrade_returnsFalse() {
        val show = shouldShowWhatsNew(
            currentCode = 2,
            lastSeenCode = 3,
            isFreshInstall = false,
            hasNotes = true,
        )
        assertFalse("Downgrading to older version should not show sheet", show)
    }

    @Test
    fun shouldShowWhatsNew_onSkippedVersions_returnsTrue() {
        val show = shouldShowWhatsNew(
            currentCode = 5,
            lastSeenCode = 2,
            isFreshInstall = false,
            hasNotes = true,
        )
        assertTrue("Skipping intermediate versions should still show sheet for current version", show)
    }

    // --- Settings Row Fallback Tests ---

    @Test
    fun getNotesForDisplay_withMatchingVersion_returnsMatchingNotes() {
        val entry = WhatsNewRepository.getNotesForDisplay(3)
        assertNotNull(entry)
        assertEquals(3, entry?.versionCode)
        assertEquals("1.1.3", entry?.versionName)
    }

    @Test
    fun getNotesForDisplay_withUnmappedVersion_fallsBackToNewestEntry() {
        // versionCode 2 has no direct notes, so the Settings row must show the newest entry
        val entry = WhatsNewRepository.getNotesForDisplay(2)
        assertNotNull("Settings row must fall back to newest entry when currentCode has no notes", entry)
        assertEquals(13, entry?.versionCode)
        assertEquals("1.9.0", entry?.versionName)
    }

    @Test
    fun getNotesForDisplay_withFutureUnknownVersion_fallsBackToNewestEntry() {
        val entry = WhatsNewRepository.getNotesForDisplay(999)
        assertNotNull(entry)
        assertEquals(13, entry?.versionCode)
    }

    @Test
    fun getNotesForDisplay_forVersion13_returnsNotesFor190() {
        val entry = WhatsNewRepository.getNotesForDisplay(13)
        assertNotNull(entry)
        assertEquals(13, entry?.versionCode)
        assertEquals("1.9.0", entry?.versionName)
        assertEquals(4, entry?.items?.size)
        assertEquals(WhatsNewTag.NEW, entry?.items?.first()?.tag)
    }

    @Test
    fun getNotesForDisplay_forVersion12_returnsNotesFor183() {
        val entry = WhatsNewRepository.getNotesForDisplay(12)
        assertNotNull(entry)
        assertEquals(12, entry?.versionCode)
        assertEquals("1.8.3", entry?.versionName)
        assertEquals(3, entry?.items?.size)
        assertEquals(WhatsNewTag.NEW, entry?.items?.first()?.tag)
    }

    @Test
    fun getNotesForDisplay_forVersion11_returnsGuidedPanelsV2NotesFor182() {
        val entry = WhatsNewRepository.getNotesForDisplay(11)
        assertNotNull(entry)
        assertEquals(11, entry?.versionCode)
        assertEquals("1.8.2", entry?.versionName)
        assertEquals(4, entry?.items?.size)
        assertEquals(WhatsNewTag.NEW, entry?.items?.first()?.tag)
    }

    @Test
    fun getNotesForDisplay_forVersion10_returnsGuidedPanelsAndFixesFor181() {
        val entry = WhatsNewRepository.getNotesForDisplay(10)
        assertEquals(10, entry?.versionCode)
        assertEquals("1.8.1", entry?.versionName)
        assertEquals(5, entry?.items?.size)
        assertEquals(WhatsNewTag.NEW, entry?.items?.first()?.tag)
    }

    @Test
    fun getNotesForDisplay_forVersion4_returnsFourItemsFor114() {
        val entry = WhatsNewRepository.getNotesForDisplay(4)
        assertNotNull(entry)
        assertEquals(4, entry?.versionCode)
        assertEquals("1.1.4", entry?.versionName)
        assertEquals(4, entry?.items?.size)
    }

    @Test
    fun getNotesForDisplay_forVersion5_returnsFiveItemsFor115() {
        val entry = WhatsNewRepository.getNotesForDisplay(5)
        assertNotNull(entry)
        assertEquals(5, entry?.versionCode)
        assertEquals("1.1.5", entry?.versionName)
        assertEquals(5, entry?.items?.size)
    }

    @Test
    fun getNotesForDisplay_forVersion6_returnsFiveItemsFor116() {
        val entry = WhatsNewRepository.getNotesForDisplay(6)
        assertNotNull(entry)
        assertEquals(6, entry?.versionCode)
        assertEquals("1.1.6", entry?.versionName)
        assertEquals(5, entry?.items?.size)
    }

    @Test
    fun getNotesForDisplay_forVersion7_returnsSixItemsFor160() {
        val entry = WhatsNewRepository.getNotesForDisplay(7)
        assertNotNull(entry)
        assertEquals(7, entry?.versionCode)
        assertEquals("1.6.0", entry?.versionName)
        assertEquals(6, entry?.items?.size)
    }

    @Test
    fun getNotesForDisplay_forVersion8_returnsFiveItemsFor170() {
        val entry = WhatsNewRepository.getNotesForDisplay(8)
        assertNotNull(entry)
        assertEquals(8, entry?.versionCode)
        assertEquals("1.7.0", entry?.versionName)
        assertEquals(5, entry?.items?.size)
    }

    // --- Storage Round Trip Tests ---

    @Test
    fun storage_roundTrip_storesAndRetrievesVersionCode() {
        val prefs = InMemorySharedPreferences()
        val storage = SharedPreferencesWhatsNewStorage(prefs)

        assertNull("Initial state should be null", storage.getLastSeenVersionCode())

        storage.setLastSeenVersionCode(3)
        assertEquals(3, storage.getLastSeenVersionCode())

        storage.setLastSeenVersionCode(4)
        assertEquals(4, storage.getLastSeenVersionCode())
    }

    // --- Controller Workflow Tests ---

    @Test
    fun controller_onFreshInstall_silentlyRecordsCurrentCodeAndReturnsFalse() {
        val prefs = InMemorySharedPreferences()
        val storage = SharedPreferencesWhatsNewStorage(prefs)
        val controller = WhatsNewController(
            storage = storage,
            currentVersionCode = 3,
            isFreshInstallProvider = { true },
        )

        val show = controller.shouldShowAutoSheet()
        assertFalse("Fresh install should not show sheet", show)
        assertEquals("Fresh install must record current code silently", 3, storage.getLastSeenVersionCode())

        // Subsequent check remains false
        assertFalse(controller.shouldShowAutoSheet())
    }

    @Test
    fun controller_onUpgrade_showsSheetAndRecordsOnlyWhenDismissed() {
        val prefs = InMemorySharedPreferences()
        val storage = SharedPreferencesWhatsNewStorage(prefs)
        val controller = WhatsNewController(
            storage = storage,
            currentVersionCode = 3,
            isFreshInstallProvider = { false },
        )

        // Initial check: should show
        assertTrue("Upgrader must see sheet", controller.shouldShowAutoSheet())
        assertNull("Showing the sheet must NOT record lastSeenCode yet", storage.getLastSeenVersionCode())

        // Dismissal saves lastSeenCode
        controller.onAutoSheetDismissed()
        assertEquals("Dismissing sheet records lastSeenCode", 3, storage.getLastSeenVersionCode())

        // Re-check: now false
        assertFalse("Once dismissed, sheet should not show again", controller.shouldShowAutoSheet())
    }

    @Test
    fun controller_onPreReleaseTestBuild_showsNothingAndDoesNotRecord() {
        val prefs = InMemorySharedPreferences()
        val storage = SharedPreferencesWhatsNewStorage(prefs)
        val controller = WhatsNewController(
            storage = storage,
            currentVersionCode = 2, // No notes defined for versionCode 2
            isFreshInstallProvider = { false },
        )

        assertFalse("Test build with no notes should show nothing", controller.shouldShowAutoSheet())
        assertNull("Test build must not record lastSeenCode", storage.getLastSeenVersionCode())
    }

    // --- Content Verification ---

    @Test
    fun releaseNotes_v3_containsExpectedLines() {
        val entry = WhatsNewRepository.getNotesForVersion(3)
        assertNotNull("Version 3 notes must exist", entry)
        assertEquals(5, entry?.items?.size)

        val expectedItems = listOf(
            WhatsNewTag.NEW to org.hello.reader.R.string.whats_new_v3_item_1,
            WhatsNewTag.NEW to org.hello.reader.R.string.whats_new_v3_item_2,
            WhatsNewTag.FASTER to org.hello.reader.R.string.whats_new_v3_item_3,
            WhatsNewTag.FIXED to org.hello.reader.R.string.whats_new_v3_item_4,
            WhatsNewTag.FIXED to org.hello.reader.R.string.whats_new_v3_item_5,
        )

        val actualItems = entry?.items?.map { it.tag to it.textRes }
        assertEquals(expectedItems, actualItems)
    }
}
