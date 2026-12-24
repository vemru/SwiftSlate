package com.musheer360.swiftslate.manager

import com.musheer360.swiftslate.model.OnDeviceModels
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

class OnDeviceModelManagerTest {

    @Test
    fun sha256Of_matches_known_digest() {
        val file = Files.createTempDirectory("odm").toFile().resolve("hello.txt")
        file.writeText("hello world")
        try {
            assertEquals(
                "b94d27b9934d3e08a52e52d7da7dabfac484efe37a5380ee9088f7ace2efcde9",
                OnDeviceModelManager.sha256Of(file)
            )
        } finally {
            file.parentFile.deleteRecursively()
        }
    }

    @Test
    fun statusOf_classifies_missing_ready_and_wrong_size() {
        val dir = Files.createTempDirectory("odm-status").toFile()
        try {
            val spec = OnDeviceModels.spec(OnDeviceModels.SMOLLM2_ID)
            val file = File(dir, spec.fileName)
            assertEquals(OnDeviceModelManager.Status.MISSING, OnDeviceModelManager.statusOf(file, spec))

            // Sparse: exact pinned size without writing 270 MB.
            java.io.RandomAccessFile(file, "rw").use { it.setLength(spec.sizeBytes) }
            assertEquals(OnDeviceModelManager.Status.READY, OnDeviceModelManager.statusOf(file, spec))

            java.io.RandomAccessFile(file, "rw").use { it.setLength(spec.sizeBytes - 1) }
            assertEquals(OnDeviceModelManager.Status.WRONG_SIZE, OnDeviceModelManager.statusOf(file, spec))
        } finally {
            dir.deleteRecursively()
        }
    }
}
