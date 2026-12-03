package org.hello.reader.core.util

import android.content.Context
import android.net.Uri
import java.io.File
import java.net.URLDecoder
import org.hello.reader.BuildConfig

/**
 * Enforces security policy on book cover locations and URIs.
 *
 * Restricts cover URIs to:
 * 1. Network schemes (http/https): Allowed for remote fetching over the network; never granted as-is.
 * 2. File scheme (file:): Strictly constrained to canonical paths within:
 *    - `filesDir/books`
 *    - `filesDir/covers`
 *    - `filesDir/servers`
 *    No other directories (cacheDir, shared_prefs, root filesDir, system paths) or traversal/symlink escapes.
 * 3. Content scheme (content:): Authority must strictly match [ownAuthority]
 *    ("${packageName}.fileprovider").
 *
 * All other schemes (javascript, data, etc.), nulls, blanks, or malformed URIs are rejected.
 */
object CoverUriPolicy {

    val ALLOWED_DIRS = listOf("books", "covers", "servers")

    /**
     * Checks if [uriString] conforms to the cover URI security policy.
     */
    fun isAllowed(
        uriString: String?,
        filesDir: File,
        ownAuthority: String,
    ): Boolean {
        if (uriString == null || uriString.isBlank()) return false
        val trimmed = uriString.trim()

        val colonIdx = trimmed.indexOf(':')
        if (colonIdx <= 0) return false
        val scheme = trimmed.substring(0, colonIdx).lowercase()

        return when (scheme) {
            "http", "https" -> true

            "content" -> {
                if (!trimmed.startsWith("content://", ignoreCase = true)) return false
                val afterScheme = trimmed.substring("content://".length)
                val endOfAuth = afterScheme.indexOfAny(charArrayOf('/', '?', '#'))
                val authority = if (endOfAuth >= 0) afterScheme.substring(0, endOfAuth) else afterScheme
                authority.isNotEmpty() && authority == ownAuthority
            }

            "file" -> {
                val rawPath = when {
                    trimmed.startsWith("file://", ignoreCase = true) -> {
                        val pathAfterScheme = trimmed.substring("file://".length)
                        if (pathAfterScheme.startsWith("localhost/", ignoreCase = true)) {
                            pathAfterScheme.substring("localhost".length)
                        } else {
                            pathAfterScheme
                        }
                    }
                    trimmed.startsWith("file:/", ignoreCase = true) -> {
                        trimmed.substring("file:".length)
                    }
                    else -> return false
                }

                if (rawPath.isBlank()) return false

                val cleanPath = rawPath.substringBefore('?').substringBefore('#')
                val decodedPath = runCatching {
                    URLDecoder.decode(cleanPath.replace("+", "%2B"), "UTF-8")
                }.getOrNull() ?: return false

                val targetFile = File(decodedPath)
                val targetCanonical = runCatching { targetFile.canonicalFile }.getOrNull() ?: return false
                val targetPath = targetCanonical.path

                ALLOWED_DIRS.any { dirName ->
                    val dir = File(filesDir, dirName)
                    val dirCanonical = runCatching { dir.canonicalFile }.getOrNull() ?: return@any false
                    val dirPath = dirCanonical.path
                    targetPath.startsWith(dirPath + File.separator)
                }
            }

            else -> false
        }
    }

    /**
     * Checks if [uri] conforms to the cover URI security policy.
     */
    fun isAllowed(
        uri: Uri?,
        filesDir: File,
        ownAuthority: String,
    ): Boolean = isAllowed(uri?.toString(), filesDir, ownAuthority)

    /**
     * Context convenience overload for [uriString].
     */
    fun isAllowed(
        uriString: String?,
        context: Context,
    ): Boolean {
        val authority = runCatching { context.packageName }.getOrNull()?.let { "$it.fileprovider" }
            ?: "${BuildConfig.APPLICATION_ID}.fileprovider"
        return isAllowed(uriString, context.filesDir, authority)
    }

    /**
     * Context convenience overload for [uri].
     */
    fun isAllowed(
        uri: Uri?,
        context: Context,
    ): Boolean = isAllowed(uri?.toString(), context)
}
