package org.hisn.vision.shield.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class VisionModelAssetsVerificationTest {

    @Test
    fun `offline quantized TFLite models are bundled under 25MB with valid headers and SHA256`() {
        val modelsDir = File("src/main/assets/models").takeIf { it.isDirectory }
            ?: File("vision-shield/src/main/assets/models")
        assertTrue("Expected models directory to exist", modelsDir.isDirectory)

        val expectedHashes = mapOf(
            "blaze_face_short_range.tflite" to "b4578f35940bf5a1a655214a1cce5cab13eba73c1297cd78e1a04c2380b0152f",
            "ssd_mobilenet_v1_person_quant.tflite" to "e4b118e5e4531945de2e659742c7c590f7536f8d0ed26d135abcfe83b4779d13",
            "gender_classifier_q.tflite" to "7ab000d530a005ccd605a2826485b23d08690d0e4fb23bc4589a5b03861750c0",
        )

        var totalBytes = 0L
        for ((name, expectedSha256) in expectedHashes) {
            val file = File(modelsDir, name)
            assertTrue("Missing bundled model $name", file.isFile)
            val bytes = file.readBytes()
            totalBytes += bytes.size.toLong()
            assertTrue("$name must be non-empty", bytes.size > 1024)
            // TFLite FlatBuffer file identifier "TFL3" at bytes 4..7
            val magic = String(bytes.copyOfRange(4, 8), Charsets.US_ASCII)
            assertEquals("Expected TFL3 FlatBuffer header in $name", "TFL3", magic)

            val sha256 = MessageDigest.getInstance("SHA-256")
                .digest(bytes)
                .joinToString("") { "%02x".format(it) }
            assertEquals("SHA-256 mismatch for $name", expectedSha256, sha256)
        }

        assertTrue(
            "Total model bundle size ($totalBytes bytes) must be < 25MB (ROADMAP Phase 3)",
            totalBytes < 25L * 1024L * 1024L,
        )
    }
}
