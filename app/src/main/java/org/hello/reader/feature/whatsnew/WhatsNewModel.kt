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
        13 to WhatsNewEntry(
            versionCode = 13,
            versionName = "1.9.0",
            items = listOf(
                WhatsNewItem(tag = WhatsNewTag.NEW, textRes = R.string.whats_new_v13_item_1),
                WhatsNewItem(tag = WhatsNewTag.NEW, textRes = R.string.whats_new_v13_item_2),
                WhatsNewItem(tag = WhatsNewTag.FIXED, textRes = R.string.whats_new_v13_item_3),
                WhatsNewItem(tag = WhatsNewTag.FIXED, textRes = R.string.whats_new_v13_item_4),
            ),
        ),
        12 to WhatsNewEntry(
            versionCode = 12,
            versionName = "1.8.3",
            items = listOf(
                WhatsNewItem(tag = WhatsNewTag.NEW, textRes = R.string.whats_new_v12_item_1),
                WhatsNewItem(tag = WhatsNewTag.FIXED, textRes = R.string.whats_new_v12_item_2),
                WhatsNewItem(tag = WhatsNewTag.FIXED, textRes = R.string.whats_new_v12_item_3),
            ),
        ),
        11 to WhatsNewEntry(
            versionCode = 11,
            versionName = "1.8.2",
            items = listOf(
                WhatsNewItem(tag = WhatsNewTag.NEW, textRes = R.string.whats_new_v11_item_1),
                WhatsNewItem(tag = WhatsNewTag.NEW, textRes = R.string.whats_new_v11_item_2),
                WhatsNewItem(tag = WhatsNewTag.NEW, textRes = R.string.whats_new_v11_item_3),
                WhatsNewItem(tag = WhatsNewTag.FIXED, textRes = R.string.whats_new_v11_item_4),
            ),
        ),
        10 to WhatsNewEntry(
            versionCode = 10,
            versionName = "1.8.1",
            items = listOf(
                WhatsNewItem(tag = WhatsNewTag.NEW, textRes = R.string.whats_new_v10_item_1),
                WhatsNewItem(tag = WhatsNewTag.NEW, textRes = R.string.whats_new_v10_item_2),
                WhatsNewItem(tag = WhatsNewTag.FIXED, textRes = R.string.whats_new_v10_item_3),
                WhatsNewItem(tag = WhatsNewTag.FIXED, textRes = R.string.whats_new_v10_item_4),
                WhatsNewItem(tag = WhatsNewTag.FIXED, textRes = R.string.whats_new_v10_item_5),
            ),
        ),
        8 to WhatsNewEntry(
            versionCode = 8,
            versionName = "1.7.0",
            items = listOf(
                WhatsNewItem(tag = WhatsNewTag.NEW, textRes = R.string.whats_new_v8_item_1),
                WhatsNewItem(tag = WhatsNewTag.NEW, textRes = R.string.whats_new_v8_item_2),
                WhatsNewItem(tag = WhatsNewTag.NEW, textRes = R.string.whats_new_v8_item_3),
                WhatsNewItem(tag = WhatsNewTag.NEW, textRes = R.string.whats_new_v8_item_4),
                WhatsNewItem(tag = WhatsNewTag.FIXED, textRes = R.string.whats_new_v8_item_5),
            ),
        ),
        7 to WhatsNewEntry(
            versionCode = 7,
            versionName = "1.6.0",
            items = listOf(
                WhatsNewItem(tag = WhatsNewTag.NEW, textRes = R.string.whats_new_v7_item_1),
                WhatsNewItem(tag = WhatsNewTag.NEW, textRes = R.string.whats_new_v7_item_2),
                WhatsNewItem(tag = WhatsNewTag.NEW, textRes = R.string.whats_new_v7_item_3),
                WhatsNewItem(tag = WhatsNewTag.NEW, textRes = R.string.whats_new_v7_item_4),
                WhatsNewItem(tag = WhatsNewTag.FIXED, textRes = R.string.whats_new_v7_item_5),
                WhatsNewItem(tag = WhatsNewTag.FIXED, textRes = R.string.whats_new_v7_item_6),
            ),
        ),
        6 to WhatsNewEntry(
            versionCode = 6,
            versionName = "1.1.6",
            items = listOf(
                WhatsNewItem(tag = WhatsNewTag.NEW, textRes = R.string.whats_new_v6_item_1),
                WhatsNewItem(tag = WhatsNewTag.NEW, textRes = R.string.whats_new_v6_item_2),
                WhatsNewItem(tag = WhatsNewTag.NEW, textRes = R.string.whats_new_v6_item_3),
                WhatsNewItem(tag = WhatsNewTag.FIXED, textRes = R.string.whats_new_v6_item_4),
                WhatsNewItem(tag = WhatsNewTag.FIXED, textRes = R.string.whats_new_v6_item_5),
            ),
        ),
        5 to WhatsNewEntry(
            versionCode = 5,
            versionName = "1.1.5",
            items = listOf(
                WhatsNewItem(tag = WhatsNewTag.NEW, textRes = R.string.whats_new_v5_item_1),
                WhatsNewItem(tag = WhatsNewTag.NEW, textRes = R.string.whats_new_v5_item_2),
                WhatsNewItem(tag = WhatsNewTag.NEW, textRes = R.string.whats_new_v5_item_3),
                WhatsNewItem(tag = WhatsNewTag.FIXED, textRes = R.string.whats_new_v5_item_4),
                WhatsNewItem(tag = WhatsNewTag.FIXED, textRes = R.string.whats_new_v5_item_5),
            ),
        ),
        4 to WhatsNewEntry(
            versionCode = 4,
            versionName = "1.1.4",
            items = listOf(
                WhatsNewItem(tag = WhatsNewTag.FASTER, textRes = R.string.whats_new_v4_item_1),
                WhatsNewItem(tag = WhatsNewTag.FASTER, textRes = R.string.whats_new_v4_item_2),
                WhatsNewItem(tag = WhatsNewTag.FASTER, textRes = R.string.whats_new_v4_item_3),
                WhatsNewItem(tag = WhatsNewTag.FIXED, textRes = R.string.whats_new_v4_item_4),
            ),
        ),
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
