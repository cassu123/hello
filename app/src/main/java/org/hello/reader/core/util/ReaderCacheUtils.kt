package org.hello.reader.core.util

import androidx.annotation.VisibleForTesting
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Shared file-level caching utilities for atomic writes, prefix-scoped LRU eviction,
 * and cache directory resolution.
 */
object ReaderCacheUtils {

    const val MAX_CACHE_FILES = 20

    @set:VisibleForTesting
    internal var writeScope: CoroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> },
    )

    fun resolveCacheDir(baseDir: File?): File? {
        if (baseDir == null) return null
        return if (baseDir.name == "reader-cache") baseDir else File(baseDir, "reader-cache")
    }

    @VisibleForTesting
    internal fun tempFileFor(targetFile: File): File =
        File(targetFile.parentFile, "${targetFile.name}.${UUID.randomUUID()}.tmp")

    /**
     * Atomically writes [writeBlock] to [targetFile] via an adjacent .tmp file.
     */
    fun atomicWrite(targetFile: File, writeBlock: (OutputStream) -> Unit) {
        val parent = targetFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmpFile = tempFileFor(targetFile)
        try {
            tmpFile.outputStream().buffered().use { out ->
                writeBlock(out)
                out.flush()
            }
            if (!tmpFile.renameTo(targetFile)) {
                Files.move(
                    tmpFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            }
        } catch (e: Exception) {
            tmpFile.delete()
            throw e
        }
    }

    /**
     * Updates the lastModified timestamp of [file] to now (for LRU tracking on hits).
     */
    fun touch(file: File) {
        runCatching {
            file.setLastModified(System.currentTimeMillis())
        }
    }

    /**
     * Deletes orphaned `*.tmp` files older than [maxAgeMs] (default 1 hour).
     * Preserves fresh `.tmp` files (which may be in-flight writes) and all non-`.tmp` files.
     */
    fun sweepStaleTemps(
        dir: File,
        maxAgeMs: Long = 3_600_000L,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (!dir.isDirectory) return
        val files = dir.listFiles { f ->
            f.isFile && f.name.endsWith(".tmp")
        } ?: return
        val cutoff = nowMs - maxAgeMs
        for (file in files) {
            if (file.lastModified() < cutoff) {
                file.delete()
            }
        }
    }

    /**
     * Evicts oldest files matching [prefix], keeping at most [maxFiles].
     * Never deletes files with other prefixes or in-flight .tmp files.
     * Also sweeps orphaned .tmp files older than 1 hour.
     */
    fun evictOldFiles(cacheDir: File, prefix: String, maxFiles: Int = MAX_CACHE_FILES) {
        if (!cacheDir.isDirectory) return
        sweepStaleTemps(cacheDir)
        val files = cacheDir.listFiles { f ->
            f.isFile && f.name.startsWith(prefix) && !f.name.endsWith(".tmp")
        } ?: return
        if (files.size > maxFiles) {
            val sorted = files.sortedByDescending { it.lastModified() }
            sorted.drop(maxFiles).forEach { it.delete() }
        }
    }

    fun sha256(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hash = digest.digest(input.toByteArray(Charsets.UTF_8))
        return hash.joinToString("") { "%02x".format(it) }
    }
}
