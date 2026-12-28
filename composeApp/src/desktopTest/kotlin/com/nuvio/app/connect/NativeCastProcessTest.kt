package com.nuvio.app.connect

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NativeCastProcessTest {
    @Test
    fun bundledRuntimeStartsAndAnswersPrivatePipeHandshake() {
      runBlocking {
        assertTrue(NativeCastProcess.isAvailable())
        val process = NativeCastProcess { }
        try {
            val hello = process.request("hello")
            assertEquals(1, hello.getValue("protocolVersion").jsonPrimitive.int)
            assertEquals("false", process.request("status").getValue("connected").jsonPrimitive.content)
            process.request("disconnect")
        } finally {
            process.close()
        }
      }
    }
}
