package org.hello.reader.core.engine.audio

/**
 * SU6 trust tiers for media controllers (pure, JVM-testable).
 *
 * Trusted = this app, the system media notification, Android Auto / Automotive (Media3's own
 * detection, not hard-coded package names), or a controller the platform marks trusted
 * (system/privileged apps such as Bluetooth, which hold MEDIA_CONTENT_CONTROL).
 * Everyone else is untrusted: transport controls only, no library browsing or cover grants.
 */
object MediaControllerTrust {
    fun isTrusted(
        ownPackage: String,
        controllerPackage: String,
        isMediaNotification: Boolean,
        isAutomotive: Boolean,
        isAutoCompanion: Boolean,
        isSystemTrusted: Boolean,
    ): Boolean = controllerPackage == ownPackage || isMediaNotification || isAutomotive || isAutoCompanion || isSystemTrusted
}
