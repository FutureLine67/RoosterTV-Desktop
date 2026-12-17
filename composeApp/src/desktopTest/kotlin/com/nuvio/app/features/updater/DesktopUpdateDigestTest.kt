package com.nuvio.app.features.updater

import kotlin.io.path.createTempFile
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopUpdateDigestTest {
    @Test
    fun verifiesFileBeforeLaunchingAndRejectsTampering() {
        val file = createTempFile().toFile()
        val digest = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        try {
            file.writeText("abc")
            assertTrue(matchesInstallerDigest(file, digest))
            assertFalse(matchesInstallerDigest(file, null))
            assertFalse(matchesInstallerDigest(file, "a".repeat(64)))
            file.appendText("x")
            assertFalse(matchesInstallerDigest(file, digest))
        } finally {
            file.delete()
        }
    }
}
