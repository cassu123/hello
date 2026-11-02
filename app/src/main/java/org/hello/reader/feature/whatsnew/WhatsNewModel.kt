package org.hello.reader.feature.whatsnew

import androidx.annotation.StringRes
import org.hello.reader.R

enum class WhatsNewTag(@StringRes val labelRes: Int) {
    NEW(R.string.whats_new_tag_new),
    FASTER(R.string.whats_new_tag_faster),
    FIXED(R.string.whats_new_tag_fixed),
}

/**
 * An individual feature note or fix in a release.
 */
data class WhatsNewItem(
    val tag: WhatsNewTag,
    @StringRes val textRes: Int,
)

/**
 * Release notes for a specific version.
 */
data class WhatsNewEntry(
    val versionCode: Int,
    val versionName: String,
    val items: List<WhatsNewItem>,
)

/**
 * Embedded release notes mapped by versionCode.
 */
object WhatsNewRepository {

    val RELEASE_NOTES: Map<Int, WhatsNewEntry> = mapOf(
        3 to WhatsNewEntry(
            versionCode = 3,
            versionName = "1.1.3",
            items = listOf(
                WhatsNewItem(
                    tag = WhatsNewTag.NEW,
                    textRes = R.string.whats_new_v3_item_1,
                ),
                WhatsNewItem(
                    tag = WhatsNewTag.NEW,
                    textRes = R.string.whats_new_v3_item_2,
                ),
                WhatsNewItem(
                    tag = WhatsNewTag.FASTER,
                    textRes = R.string.whats_new_v3_item_3,
                ),
                WhatsNewItem(
                    tag = WhatsNewTag.FIXED,
                    textRes = R.string.whats_new_v3_item_4,
                ),
                WhatsNewItem(
                    tag = WhatsNewTag.FIXED,
                    textRes = R.string.whats_new_v3_item_5,
                ),
            ),
        ),
    )

    fun getNotesForVersion(versionCode: Int): WhatsNewEntry? = RELEASE_NOTES[versionCode]

    fun getLatestNotes(): WhatsNewEntry? = RELEASE_NOTES.maxByOrNull { it.key }?.value

    /**
     * Returns notes for the specified version, falling back to the newest entry
     * if the requested version has no notes (e.g. for pre-release test builds).
     */
    fun getNotesForDisplay(versionCode: Int): WhatsNewEntry? =
        getNotesForVersion(versionCode) ?: getLatestNotes()
}
