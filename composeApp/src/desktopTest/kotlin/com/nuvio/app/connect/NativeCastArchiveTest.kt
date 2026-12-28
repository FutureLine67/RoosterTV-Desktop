package com.nuvio.app.connect

import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class NativeCastArchiveTest {
    private val root = Path.of(System.getProperty("java.io.tmpdir"), "rooster-cast-test").toAbsolutePath()

    @Test
    fun packagedLibrariesStayInsideRuntimeDirectory() {
        assertEquals(root.resolve("_internal/library.dll"), NativeCastProcess.checkedEntryPath(root, "_internal/library.dll"))
    }

    @Test
    fun extractionRejectsTraversalAndWindowsSeparators() {
        listOf("../outside", "_internal/../../outside", "..\\outside", "").forEach { name ->
            assertFailsWith<IllegalArgumentException> { NativeCastProcess.checkedEntryPath(root, name) }
        }
    }

    @Test
    fun localMediaPermitsOnlyNumericPrivateHttpAddresses() {
        listOf("http://10.0.2.2:8765/test.mp4", "http://127.0.0.1/test.mp4", "http://192.168.1.10/test.mp4").forEach {
            ConnectMediaRules.validateCastUrl(it)
        }
        listOf("http://8.8.8.8/v", "http://10.a.0.0.1/v", "http://10.0.0.1.example.org/v", "http://10.0.0.1@evil.org/v", "http://[::1]/v").forEach {
            assertFailsWith<ConnectApiException> { ConnectMediaRules.validateCastUrl(it) }
        }
    }
}
