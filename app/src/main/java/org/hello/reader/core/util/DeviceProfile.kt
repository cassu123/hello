package org.hello.reader.core.util

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build

object DeviceProfile {

    private val HISENSE_EINK_MODEL_REGEX = Regex(
        """(^|[^a-z0-9])(a5|a6|a7|a9|touch|hi\s*reader)($|[^a-z0-9])|hlte""",
        RegexOption.IGNORE_CASE,
    )

    private val ONYX_COLOR_MODEL_REGEX = Regex(
        """\bcolor\b|go\s*color|gocolor|tab\s*(?:mini|ultra)\s*c(?:\b|pro)|note\s*air\s*\d*\s*c\b|nova\s*(?:air|3)?\s*c\b|kaleido""",
        RegexOption.IGNORE_CASE,
    )

    private val COLOR_EINK_KEYWORD_REGEX = Regex(
        """\bcolor\b|\bcolour\b|\bcc\b|kaleido|gallery\s*3""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Detects if the host device is an e-reader / E-Ink device (such as Onyx Boox Go Color 7,
     * Boox Page, Boox Palma, Kobo, Supernote, etc.).
     */
    fun isEInkDevice(
        manufacturer: String? = null,
        brand: String? = null,
        model: String? = null,
        device: String? = null,
    ): Boolean {
        val m = (manufacturer ?: safeBuildManufacturer()).lowercase()
        val b = (brand ?: safeBuildBrand()).lowercase()
        val mod = (model ?: safeBuildModel()).lowercase()
        val d = (device ?: safeBuildDevice()).lowercase()

        val isOnyxBoox = m.contains("onyx") ||
            b.contains("onyx") ||
            mod.contains("boox") ||
            d.contains("boox") ||
            mod.contains("palma")

        val isHisenseEInk = (m.contains("hisense") || b.contains("hisense")) &&
            (HISENSE_EINK_MODEL_REGEX.containsMatchIn(mod) || HISENSE_EINK_MODEL_REGEX.containsMatchIn(d))

        val isOtherEInk = m.contains("kobo") || b.contains("kobo") ||
            m.contains("tolino") || b.contains("tolino") ||
            m.contains("supernote") || b.contains("supernote") ||
            m.contains("pocketbook") || b.contains("pocketbook") ||
            m.contains("bigme") || b.contains("bigme") ||
            m.contains("boyue") || b.contains("boyue") ||
            m.contains("meebook") || b.contains("meebook") ||
            mod.contains("inkpalm") || d.contains("inkpalm")

        return isOnyxBoox || isHisenseEInk || isOtherEInk
    }

    /**
     * Detects if the host device is specifically an Onyx Boox device with EPD hardware.
     */
    fun isOnyxDevice(
        manufacturer: String? = null,
        brand: String? = null,
        model: String? = null,
        device: String? = null,
    ): Boolean {
        val m = (manufacturer ?: safeBuildManufacturer()).lowercase()
        val b = (brand ?: safeBuildBrand()).lowercase()
        val mod = (model ?: safeBuildModel()).lowercase()
        val d = (device ?: safeBuildDevice()).lowercase()
        return m.contains("onyx") || b.contains("onyx") || mod.contains("boox") || d.contains("boox") || mod.contains("palma")
    }

    /**
     * Detects if the host device is a Color Onyx Boox E-Ink device (e.g. Onyx Boox Go Color 7,
     * Tab Mini C, Tab Ultra C, Note Air 3C / 4C).
     */
    fun isOnyxColorDevice(
        manufacturer: String? = null,
        brand: String? = null,
        model: String? = null,
        device: String? = null,
    ): Boolean {
        if (!isOnyxDevice(manufacturer, brand, model, device)) return false
        val mod = (model ?: safeBuildModel()).lowercase()
        val d = (device ?: safeBuildDevice()).lowercase()
        return ONYX_COLOR_MODEL_REGEX.containsMatchIn(mod) || ONYX_COLOR_MODEL_REGEX.containsMatchIn(d)
    }

    /**
     * Detects if the host device is a Color E-Ink / Kaleido device (such as Onyx Boox Go Color 7,
     * PocketBook Era Color, Kobo Libra Colour, Bigme B751C, Hisense A7 CC).
     * Non-E-Ink tablets or phones containing "Color" never match.
     */
    fun isColorEInkDevice(
        manufacturer: String? = null,
        brand: String? = null,
        model: String? = null,
        device: String? = null,
    ): Boolean {
        if (!isEInkDevice(manufacturer, brand, model, device)) return false
        if (isOnyxColorDevice(manufacturer, brand, model, device)) return true
        val mod = (model ?: safeBuildModel()).lowercase()
        val d = (device ?: safeBuildDevice()).lowercase()
        return COLOR_EINK_KEYWORD_REGEX.containsMatchIn(mod) || COLOR_EINK_KEYWORD_REGEX.containsMatchIn(d)
    }

    /**
     * Recommends the effective full-screen refresh interval for image-heavy / comic pages.
     * Preserves `0` (user opted out). On Color E-Ink (e.g. Onyx Boox Go Color 7), caps at
     * every 2 pages to clear Kaleido 3 CFA color ghosting; on monochrome E-Ink caps at 3 pages.
     */
    fun recommendedImageRefreshInterval(
        configuredInterval: Int,
        isColorEInk: Boolean = isCurrentDeviceColorEInk,
        isEInk: Boolean = isCurrentDeviceEInk,
    ): Int {
        if (configuredInterval <= 0) return 0
        return when {
            isColorEInk -> minOf(configuredInterval, 2)
            isEInk -> minOf(configuredInterval, 3)
            else -> configuredInterval
        }
    }

    private fun safeBuildManufacturer(): String = try { Build.MANUFACTURER.orEmpty() } catch (_: Throwable) { "" }
    private fun safeBuildBrand(): String = try { Build.BRAND.orEmpty() } catch (_: Throwable) { "" }
    private fun safeBuildModel(): String = try { Build.MODEL.orEmpty() } catch (_: Throwable) { "" }
    private fun safeBuildDevice(): String = try { Build.DEVICE.orEmpty() } catch (_: Throwable) { "" }

    val isCurrentDeviceEInk: Boolean by lazy {
        try {
            isEInkDevice()
        } catch (_: Throwable) {
            false
        }
    }

    val isOnyx: Boolean by lazy {
        try {
            isOnyxDevice()
        } catch (_: Throwable) {
            false
        }
    }

    val isCurrentDeviceColorEInk: Boolean by lazy {
        try {
            isColorEInkDevice()
        } catch (_: Throwable) {
            false
        }
    }
}

tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
