package com.pocketrag.app.ai

import java.io.File
import java.io.FileInputStream
import java.util.Locale

data class ResolvedModelFile(
    val file: File,
    val location: ModelStorageLocation,
)

/**
 * Resolves `.litertlm` model weights across the shared `Downloads/LiteRT-LM` directory
 * and app-private fallback storage (`filesDir/models/`).
 *
 * Resolution priority:
 * 1. Exact canonical filename in shared `Downloads/LiteRT-LM/`
 * 2. Case-insensitive canonical or family-prefix `.litertlm` match in shared `Downloads/LiteRT-LM/`
 *    (so models downloaded by other local AI apps are auto-discovered without copying)
 * 3. App-private `filesDir/models/` fallback
 */
object SharedModelResolver {

    const val DEFAULT_MIN_VALID_BYTES = 1024L * 1024L // 1 MB sanity floor
    private const val MODEL_EXTENSION = ".litertlm"

    fun resolve(
        spec: ModelSpec,
        sharedDir: File?,
        privateDir: File,
        minValidBytes: Long = DEFAULT_MIN_VALID_BYTES,
    ): ResolvedModelFile? {
        if (sharedDir != null) {
            findInSharedDir(spec, sharedDir, minValidBytes)?.let { file ->
                return ResolvedModelFile(file = file, location = ModelStorageLocation.SHARED_DOWNLOADS)
            }
        }
        val privateFile = File(privateDir, spec.fileName)
        if (isReadableValidModelFile(privateFile, minValidBytes)) {
            return ResolvedModelFile(file = privateFile, location = ModelStorageLocation.APP_PRIVATE)
        }
        return null
    }

    fun findInSharedDir(
        spec: ModelSpec,
        sharedDir: File,
        minValidBytes: Long = DEFAULT_MIN_VALID_BYTES,
    ): File? {
        val resolvedDir = resolveExistingDirectory(sharedDir) ?: return null

        val exact = File(resolvedDir, spec.fileName)
        if (isReadableValidModelFile(exact, minValidBytes)) {
            return exact
        }

        if (!resolvedDir.canRead()) {
            return null
        }

        val candidates = resolvedDir.listFiles()?.filter { candidate ->
            matchesSpecFileName(spec, candidate.name) && isReadableValidModelFile(candidate, minValidBytes)
        }.orEmpty()

        if (candidates.isEmpty()) return null

        candidates.firstOrNull { it.name.equals(spec.fileName, ignoreCase = true) }?.let { return it }
        return candidates.maxByOrNull { it.length() }
    }

    /**
     * Resolves [dir] directly or falls back to a case-insensitive sibling directory match
     * (e.g., `Download/litert-lm` when expecting `Download/LiteRT-LM` on case-sensitive volumes).
     */
    fun resolveExistingDirectory(dir: File): File? {
        if (dir.isDirectory) return dir
        val parent = dir.parentFile ?: return null
        if (!parent.isDirectory || !parent.canRead()) return null
        return parent.listFiles()?.firstOrNull { child ->
            child.isDirectory && child.name.equals(dir.name, ignoreCase = true)
        }
    }

    /**
     * Returns true if Android's `MediaStore.Downloads` auto-deduplicated an inserted filename
     * (e.g., `"gemma-4-E2B-it (1).litertlm"` instead of `"gemma-4-E2B-it.litertlm"`), which
     * indicates a file with [expectedFileName] already exists in the folder owned by another app.
     */
    fun isMediaStoreNameCollision(expectedFileName: String, actualDisplayName: String?): Boolean {
        val normalizedActual = actualDisplayName?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return !normalizedActual.equals(expectedFileName.trim(), ignoreCase = true)
    }

    fun hasModelExtension(fileName: String?): Boolean {
        val safeName = sanitizeDisplayName(fileName) ?: return false
        return safeName.lowercase(Locale.US).endsWith(MODEL_EXTENSION)
    }

    fun matchesSpecFileName(spec: ModelSpec, fileName: String): Boolean {
        val safeName = sanitizeDisplayName(fileName) ?: return false
        if (safeName.startsWith(".")) return false
        val lower = safeName.lowercase(Locale.US)
        if (!lower.endsWith(MODEL_EXTENSION)) return false
        if (lower == spec.fileName.lowercase(Locale.US)) return true
        return spec.fileNamePrefixes.any { prefix -> lower.startsWith(prefix.lowercase(Locale.US)) }
    }

    /**
     * Strips any path separators or traversal segments (`..`, `/`, `\`) from an untrusted
     * SAF `DISPLAY_NAME` before constructing a child [File] inside a target directory.
     */
    fun sanitizeDisplayName(rawName: String?): String? {
        if (rawName.isNullOrBlank()) return null
        val trimmed = rawName.trim()
        if (trimmed.contains('/') || trimmed.contains('\\') || trimmed.contains("..")) {
            return null
        }
        val base = File(trimmed).name
        if (base.isBlank() || base == "." || base == "..") return null
        return base
    }

    /**
     * Safely resolves [displayName] strictly as a direct child inside [parentDir], verifying
     * canonical path containment to block path traversal.
     */
    fun resolveSafeChild(parentDir: File, displayName: String?): File? {
        val safeName = sanitizeDisplayName(displayName) ?: return null
        val candidate = File(parentDir, safeName)
        val canonicalParent = runCatching { parentDir.canonicalPath }.getOrNull() ?: return null
        val canonicalChild = runCatching { candidate.canonicalPath }.getOrNull() ?: return null
        val expectedPrefix = if (canonicalParent.endsWith(File.separator)) {
            canonicalParent
        } else {
            canonicalParent + File.separator
        }
        return candidate.takeIf { canonicalChild.startsWith(expectedPrefix) }
    }

    /**
     * Checks existence, minimum size, and actual 1-byte POSIX readability.
     * On Android 11+ FUSE storage, `File.exists()`/`length()` may succeed on files owned by
     * another package even when `open()` fails with `EACCES`; opening 1 byte catches that cleanly.
     */
    fun isReadableValidModelFile(
        file: File,
        minValidBytes: Long = DEFAULT_MIN_VALID_BYTES,
    ): Boolean {
        if (!file.exists() || !file.isFile || !file.canRead() || file.length() < minValidBytes) {
            return false
        }
        return runCatching {
            FileInputStream(file).use { input ->
                input.read() != -1
            }
        }.getOrDefault(false)
    }
}
