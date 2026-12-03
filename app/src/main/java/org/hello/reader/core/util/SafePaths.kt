package org.hello.reader.core.util

import java.io.File

/**
 * Validates and safely resolves path components within sandbox directories.
 * Prevents directory traversal attacks via path separators, dot-dot segments,
 * and escaping symlinks.
 */
object SafePaths {

    private val SAFE_ID_REGEX = Regex("^[A-Za-z0-9._-]+$")

    /**
     * Validates whether [id] is safe to use as a directory or file name segment.
     *
     * A safe ID:
     * - Is not blank
     * - Has length between 1 and 128 characters inclusive
     * - Matches `^[A-Za-z0-9._-]+$` (alphanumeric, dot, underscore, hyphen)
     * - Is not "." or ".."
     */
    fun isSafeId(id: String): Boolean {
        if (id.isBlank() || id.length > 128) return false
        if (id == "." || id == "..") return false
        return SAFE_ID_REGEX.matches(id)
    }

    /**
     * Resolves [segments] relative to [base] ensuring that:
     * 1. Every individual segment satisfies [isSafeId].
     * 2. The resolved canonical path lies strictly within or equals [base].
     *
     * Returns null if any segment fails [isSafeId] or if the canonical path escapes [base].
     * Performs no filesystem modifications.
     */
    fun resolveInside(base: File, vararg segments: String): File? {
        if (segments.isEmpty()) return base
        for (segment in segments) {
            if (!isSafeId(segment)) return null
        }

        var candidate = base
        for (segment in segments) {
            candidate = File(candidate, segment)
        }

        val baseCanonical = base.canonicalFile
        val candidateCanonical = candidate.canonicalFile

        val basePath = baseCanonical.path
        val candidatePath = candidateCanonical.path

        val isContained = candidatePath == basePath ||
            candidatePath.startsWith(basePath + File.separator)

        return if (isContained) candidate else null
    }

    /** The only app folders a book delete may touch (SU4). */
    val DELETABLE_APP_DIRS = listOf("books", "covers", "servers")

    /**
     * True if [target]'s canonical path is strictly INSIDE filesDir/books, /covers or /servers.
     * The folders themselves (and anything outside them, including via symlinks) are refused.
     */
    fun isInsideAppDirs(filesDir: File, target: File): Boolean {
        val targetPath = runCatching { target.canonicalPath }.getOrNull() ?: return false
        return DELETABLE_APP_DIRS.any { name ->
            val dir = runCatching { File(filesDir, name).canonicalPath }.getOrNull() ?: return@any false
            targetPath.startsWith(dir + File.separator)
        }
    }

    /**
     * Deletes [path] (recursively) only when [isInsideAppDirs]. Returns true if it was allowed
     * (whether or not anything existed), false if refused. Never throws for a refused path.
     */
    fun deleteInsideAppDirs(filesDir: File?, path: String?): Boolean {
        if (filesDir == null || path.isNullOrBlank()) return false
        val target = File(path)
        if (!isInsideAppDirs(filesDir, target)) return false
        target.deleteRecursively()
        return true
    }
}
