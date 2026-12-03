package com.pocketrag.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SharedModelResolverTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun resolve_prefersSharedFolderOverAppPrivate() {
        val sharedDir = tempFolder.newFolder("Download", "LiteRT-LM")
        val privateDir = tempFolder.newFolder("private_models")

        val sharedFile = File(sharedDir, ModelRegistry.gemma4E2b.fileName).apply {
            writeBytes(ByteArray(2048) { 1 })
        }
        File(privateDir, ModelRegistry.gemma4E2b.fileName).apply {
            writeBytes(ByteArray(2048) { 2 })
        }

        val resolved = SharedModelResolver.resolve(
            spec = ModelRegistry.gemma4E2b,
            sharedDir = sharedDir,
            privateDir = privateDir,
            minValidBytes = 1024L,
        )

        assertNotNull(resolved)
        assertEquals(ModelStorageLocation.SHARED_DOWNLOADS, resolved!!.location)
        assertEquals(sharedFile.absolutePath, resolved.file.absolutePath)
    }

    @Test
    fun resolve_discoversCaseInsensitiveAndVariantFilenameInSharedFolder() {
        val sharedDir = tempFolder.newFolder("Download", "LiteRT-LM")
        val privateDir = tempFolder.newFolder("private_models")

        val variantFile = File(sharedDir, "gemma-4-e2b-it-int4.litertlm").apply {
            writeBytes(ByteArray(4096) { 7 })
        }
        File(sharedDir, "gemma-4-E2B-it.litertlm.part").apply {
            writeBytes(ByteArray(8192) { 9 })
        }

        val resolved = SharedModelResolver.resolve(
            spec = ModelRegistry.gemma4E2b,
            sharedDir = sharedDir,
            privateDir = privateDir,
            minValidBytes = 1024L,
        )

        assertNotNull(resolved)
        assertEquals(ModelStorageLocation.SHARED_DOWNLOADS, resolved!!.location)
        assertEquals(variantFile.absolutePath, resolved.file.absolutePath)
    }

    @Test
    fun resolve_fallsBackToAppPrivateWhenSharedMissing() {
        val sharedDir = File(tempFolder.root, "nonexistent/LiteRT-LM")
        val privateDir = tempFolder.newFolder("private_models")

        val privateFile = File(privateDir, ModelRegistry.embeddingGemma2.fileName).apply {
            writeBytes(ByteArray(2048) { 5 })
        }

        val resolved = SharedModelResolver.resolve(
            spec = ModelRegistry.embeddingGemma2,
            sharedDir = sharedDir,
            privateDir = privateDir,
            minValidBytes = 1024L,
        )

        assertNotNull(resolved)
        assertEquals(ModelStorageLocation.APP_PRIVATE, resolved!!.location)
        assertEquals(privateFile.absolutePath, resolved.file.absolutePath)
    }

    @Test
    fun resolve_ignoresTooSmallOrUnrelatedFiles() {
        val sharedDir = tempFolder.newFolder("Download", "LiteRT-LM")
        val privateDir = tempFolder.newFolder("private_models")

        File(sharedDir, ModelRegistry.gemma4E2b.fileName).writeBytes(ByteArray(128))
        File(sharedDir, "unrelated-model.litertlm").writeBytes(ByteArray(4096))

        val resolved = SharedModelResolver.resolve(
            spec = ModelRegistry.gemma4E2b,
            sharedDir = sharedDir,
            privateDir = privateDir,
            minValidBytes = 1024L,
        )

        assertNull(resolved)
    }

    @Test
    fun resolveSafeChild_blocksPathTraversalFromUntrustedDisplayName() {
        val sharedDir = tempFolder.newFolder("Download", "LiteRT-LM")

        assertNull(SharedModelResolver.resolveSafeChild(sharedDir, "../gemma-4-E2B-it.litertlm"))
        assertNull(SharedModelResolver.resolveSafeChild(sharedDir, "../../etc/passwd"))
        assertNull(SharedModelResolver.resolveSafeChild(sharedDir, "sub/gemma-4-E2B-it.litertlm"))
        assertNull(SharedModelResolver.resolveSafeChild(sharedDir, "..\\gemma-4-E2B-it.litertlm"))

        val valid = SharedModelResolver.resolveSafeChild(sharedDir, "gemma-4-E2B-it.litertlm")
        assertNotNull(valid)
        assertEquals(File(sharedDir, "gemma-4-E2B-it.litertlm").canonicalPath, valid!!.canonicalPath)
    }

    @Test
    fun downloadPreconditionValidator_checksStorageHeadroomAndMeteredNetwork() {
        val modelBytes = 1_000_000_000L
        val partialBytes = 400_000_000L

        val lowSpace = DownloadPreconditionValidator.evaluate(
            modelSizeBytes = modelBytes,
            alreadyDownloadedPartBytes = partialBytes,
            availableBytes = 800_000_000L, // needs 600 MB + 500 MB headroom
            isMeteredNetwork = false,
        )
        assertTrue(lowSpace is DownloadPreconditionResult.InsufficientStorage)

        val metered = DownloadPreconditionValidator.evaluate(
            modelSizeBytes = modelBytes,
            alreadyDownloadedPartBytes = partialBytes,
            availableBytes = 3_000_000_000L,
            isMeteredNetwork = true,
        )
        assertEquals(DownloadPreconditionResult.MeteredNetwork, metered)

        val ready = DownloadPreconditionValidator.evaluate(
            modelSizeBytes = modelBytes,
            alreadyDownloadedPartBytes = partialBytes,
            availableBytes = 3_000_000_000L,
            isMeteredNetwork = false,
        )
        assertEquals(DownloadPreconditionResult.Ready, ready)
    }

    @Test
    fun deviceRamInfo_flagsBelow7GbAsNotRecommendedForRag() {
        val lowRam = DeviceRamInfo.fromTotalRamBytes(5_800_000_000L)
        assertFalse(lowRam.isRecommendedForRag)

        val pixel8Gb = DeviceRamInfo.fromTotalRamBytes(7_600_000_000L)
        assertTrue(pixel8Gb.isRecommendedForRag)
    }

    @Test
    fun resolve_discoversLowercaseSharedFolderOnCaseSensitiveFilesystem() {
        val downloadDir = tempFolder.newFolder("Download")
        val lowerDir = File(downloadDir, "litert-lm").apply { mkdirs() }
        val privateDir = tempFolder.newFolder("private_models")

        val modelFile = File(lowerDir, ModelRegistry.embeddingGemma2.fileName).apply {
            writeBytes(ByteArray(2048) { 3 })
        }

        val resolved = SharedModelResolver.resolve(
            spec = ModelRegistry.embeddingGemma2,
            sharedDir = File(downloadDir, "LiteRT-LM"),
            privateDir = privateDir,
            minValidBytes = 1024L,
        )

        assertNotNull(resolved)
        assertEquals(ModelStorageLocation.SHARED_DOWNLOADS, resolved!!.location)
        assertEquals(modelFile.absolutePath, resolved.file.absolutePath)
    }

    @Test
    fun isMediaStoreNameCollision_detectsDeduplicatedSuffixes() {
        val expected = ModelRegistry.gemma4E2b.fileName
        assertFalse(SharedModelResolver.isMediaStoreNameCollision(expected, expected))
        assertFalse(SharedModelResolver.isMediaStoreNameCollision(expected, expected.lowercase()))
        assertFalse(SharedModelResolver.isMediaStoreNameCollision(expected, null))
        assertTrue(SharedModelResolver.isMediaStoreNameCollision(expected, "gemma-4-E2B-it (1).litertlm"))
        assertTrue(SharedModelResolver.isMediaStoreNameCollision(expected, "gemma-4-E2B-it (2).litertlm"))
    }

    @Test
    fun hasModelExtension_validatesLitertlmAndRejectsTraversal() {
        assertTrue(SharedModelResolver.hasModelExtension("gemma-4-E2B-it.litertlm"))
        assertTrue(SharedModelResolver.hasModelExtension("CUSTOM_MODEL.LITERTLM"))
        assertFalse(SharedModelResolver.hasModelExtension("photo.jpg"))
        assertFalse(SharedModelResolver.hasModelExtension("../gemma-4-E2B-it.litertlm"))
        assertFalse(SharedModelResolver.hasModelExtension(null))
    }
}
