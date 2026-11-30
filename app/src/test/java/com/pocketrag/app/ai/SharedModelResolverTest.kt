package com.pocketrag.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

        // E.g. downloaded by another app with lowercase / quantization suffix
        val variantFile = File(sharedDir, "gemma-4-e2b-it-int4.litertlm").apply {
            writeBytes(ByteArray(4096) { 7 })
        }
        // Incomplete .part download must be ignored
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
        val sharedDir = tempFolder.newFolder("Download", "LiteRT-LM")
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
}
