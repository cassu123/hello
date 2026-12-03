package org.hello.reader.core.model

import kotlinx.serialization.Serializable

/**
 * A self-hosted Storyteller server connection. Persisted only inside the
 * encrypted [org.hello.reader.core.security.SecurityVault].
 */
@Serializable
data class ServerProfile(
    val id: String,                 // UUID; also the server_id scope key for Room and files/
    val name: String,               // Friendly name (e.g. "Home NAS")
    val baseUrl: String,            // Normalized: scheme + host [+ port] [+ path], no trailing slash
    val authToken: String,
    val refreshToken: String? = null,
    val userId: String,
    val username: String,
    val isActive: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val lastUsedAt: Long = System.currentTimeMillis(),
    /**
     * SU8: app major version at which the user consented to an unencrypted (plain http, public
     * address) connection. Null = no consent. Only meaningful for profiles that need consent.
     */
    val insecureHttpAckMajor: Int? = null,
    /**
     * SU9: optional home-network address (e.g. http://192.168.1.10:8001). Used only on unmetered
     * Wi-Fi, when it's a home address and its status check matches [localFingerprint].
     */
    val localUrl: String? = null,
    /** SU9: "version|features" reported by [localUrl] when it was set up (a liveness check, not identity). */
    val localFingerprint: String? = null,
    /** SU9: the user explicitly accepted that a plain-http home address trusts the home network. */
    val localHttpRiskAccepted: Boolean = false,
) {
    init {
        require(baseUrl.startsWith("http://") || baseUrl.startsWith("https://")) {
            "Base URL must start with http:// or https://"
        }
        require(!baseUrl.endsWith("/")) {
            "Base URL must not end with a trailing slash"
        }
    }

    val serverLabel: String
        get() = name.ifBlank { baseUrl.removePrefix("https://").removePrefix("http://") }

    /** Never print credentials into logs or crash reports. */
    override fun toString(): String =
        "ServerProfile(id=$id, name=$name, baseUrl=$baseUrl, userId=$userId, " +
            "username=$username, isActive=$isActive)"
}
