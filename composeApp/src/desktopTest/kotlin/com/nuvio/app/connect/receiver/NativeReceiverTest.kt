package com.nuvio.app.connect.receiver

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NativeReceiverTest {
    @Test
    fun missingRuntimeIsAnErrorAndNeverAdvertisedAsRunning() = withDirectory { root ->
        val controller = AirPlayReceiverProcess(root, { null })
        controller.start()
        eventually { !controller.state.value.active }
        assertTrue(controller.state.value.message.contains("not installed"))
        assertEquals(null, controller.state.value.pin)
    }

    @Test
    fun stopDuringRuntimePreparationPreventsLateProcessLaunch() = withDirectory { root ->
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val starts = AtomicInteger()
        val executable = File(root, "uxplay.exe").apply { writeText("") }
        val controller = AirPlayReceiverProcess(root, {
            entered.countDown()
            release.await(3, TimeUnit.SECONDS)
            executable
        }, { _, _ -> starts.incrementAndGet(); FakeReceiverProcess() })
        try {
            controller.start()
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            controller.stop()
            release.countDown()
            Thread.sleep(100)
            assertEquals(0, starts.get())
            assertFalse(controller.state.value.active)
        } finally {
            release.countDown()
            controller.shutdown()
        }
    }

    @Test
    fun repeatedStartOwnsOneProcessAndStopTerminatesIt() = withDirectory { root ->
        val executable = File(root, "uxplay.exe").apply { writeText("") }
        val starts = AtomicInteger()
        val child = FakeReceiverProcess()
        val controller = AirPlayReceiverProcess(root, { executable }, { args, _ ->
            starts.incrementAndGet()
            assertTrue(args.contains("-pin"))
            assertTrue(args.contains("-reg"))
            child
        })
        try {
            controller.start()
            controller.start()
            eventually { starts.get() == 1 }
            controller.stop()
            eventually { !child.isAlive }
            assertFalse(controller.state.value.active)
            assertEquals(null, controller.state.value.pin)
        } finally {
            controller.shutdown()
        }
    }

    @Test
    fun discoveryFailureStopsProcessAndDoesNotExposeRawDeviceData() = withDirectory { root ->
        val executable = File(root, "uxplay.exe").apply { writeText("") }
        val child = FakeReceiverProcess("Initialized server socket(s)\ndnssd error: private-device-name https://secret.example/token\n")
        val controller = AirPlayReceiverProcess(root, { executable }, { _, _ -> child })
        try {
            controller.start()
            eventually { !controller.state.value.active }
            assertTrue(controller.state.value.message.contains("discovery"))
            assertFalse(controller.state.value.message.contains("private-device"))
            assertFalse(controller.state.value.message.contains("secret"))
            assertFalse(child.isAlive)
        } finally {
            controller.shutdown()
        }
    }

    @Test
    fun actualSocketMarkerEnablesListeningStatusAndPrivateSessionState() = withDirectory { root ->
        val executable = File(root, "uxplay.exe").apply { writeText("") }
        val child = FakeReceiverProcess("Initialized server socket(s)\n")
        var launched: List<String> = emptyList()
        val controller = AirPlayReceiverProcess(root, { executable }, { args, _ -> launched = args; child })
        try {
            controller.start()
            eventually { controller.state.value.message.contains("listening") }
            assertTrue(controller.state.value.pin!!.matches(Regex("[0-9]{4}")))
            val config = File(launched[launched.indexOf("-rc") + 1])
            val key = File(launched[launched.indexOf("-key") + 1])
            val register = File(launched[launched.indexOf("-reg") + 1])
            assertEquals(config.parentFile, key.parentFile)
            assertEquals(config.parentFile, register.parentFile)
            assertTrue(config.parentFile.toPath().startsWith(root.toPath()))
            controller.stop()
            eventually { !child.isAlive && !controller.state.value.active }
        } finally { controller.shutdown() }
    }

    @Test
    fun forcedStopWaitsForActualTermination() {
        val forced = AtomicInteger()
        val waitedAfterForce = AtomicInteger()
        val stubborn = object : Process() {
            private var alive = true
            override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
            override fun getInputStream(): InputStream = ByteArrayInputStream(byteArrayOf())
            override fun getErrorStream(): InputStream = ByteArrayInputStream(byteArrayOf())
            override fun waitFor(): Int = error("Use bounded termination")
            override fun waitFor(timeout: Long, unit: TimeUnit): Boolean {
                if (forced.get() == 0) return false
                waitedAfterForce.incrementAndGet()
                alive = false
                return true
            }
            override fun exitValue(): Int { check(!alive); return 0 }
            override fun destroy() = Unit
            override fun destroyForcibly(): Process { forced.incrementAndGet(); return this }
            override fun isAlive(): Boolean = alive
        }
        terminateReceiverProcess(stubborn)
        assertEquals(1, forced.get())
        assertEquals(1, waitedAfterForce.get())
        assertFalse(stubborn.isAlive)
    }

    @Test
    fun archiveChecksumFailureDoesNotExtractAnything() = withDirectory { root ->
        val destination = Files.createDirectory(root.toPath().resolve("out"))
        val bytes = archive("uxplay.exe", "receiver")
        assertFailsWith<IllegalStateException> {
            extractVerifiedReceiver(bytes.inputStream(), "0".repeat(64), destination)
        }
        assertFalse(Files.exists(destination.resolve("uxplay.exe")))
    }

    @Test
    fun archivePathsCannotEscapeExtractionDirectory() = withDirectory { root ->
        for (name in listOf("../outside.exe", "..\\outside.exe", "C:/outside.exe", "/outside.exe")) {
            val destination = Files.createTempDirectory(root.toPath(), "out-")
            val bytes = archive(name, "untrusted")
            assertFailsWith<IllegalStateException> {
                extractVerifiedReceiver(bytes.inputStream(), sha256(bytes), destination)
            }
        }
        assertFalse(File(root, "outside.exe").exists())
    }

    @Test
    fun verifiedArchivePreservesRuntimeLayout() = withDirectory { root ->
        val destination = Files.createDirectory(root.toPath().resolve("out"))
        val bytes = archive("lib/gstreamer-1.0/plugin.dll", "plugin fixture")
        extractVerifiedReceiver(bytes.inputStream(), sha256(bytes), destination)
        assertEquals("plugin fixture", Files.readString(destination.resolve("lib/gstreamer-1.0/plugin.dll")))
    }

    private fun archive(name: String, value: String): ByteArray = ByteArrayOutputStream().apply {
        ZipOutputStream(this).use {
            it.putNextEntry(ZipEntry(name))
            it.write(value.toByteArray())
            it.closeEntry()
        }
    }.toByteArray()

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

    private fun withDirectory(test: (File) -> Unit) {
        val root = Files.createTempDirectory("rooster-receiver-test-").toFile()
        try { test(root) } finally { root.deleteRecursively() }
    }

    private fun eventually(predicate: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
        while (!predicate() && System.nanoTime() < deadline) Thread.sleep(10)
        assertTrue(predicate(), "Expected receiver lifecycle transition within four seconds")
    }

    private class FakeReceiverProcess(output: String = "") : Process() {
        private val stopped = CountDownLatch(1)
        private val stdout = ByteArrayInputStream(output.toByteArray())
        override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
        override fun getInputStream(): InputStream = stdout
        override fun getErrorStream(): InputStream = ByteArrayInputStream(byteArrayOf())
        override fun waitFor(): Int { stopped.await(); return 0 }
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = stopped.await(timeout, unit)
        override fun exitValue(): Int { check(!isAlive); return 0 }
        override fun destroy() { stopped.countDown() }
        override fun destroyForcibly(): Process { destroy(); return this }
        override fun isAlive(): Boolean = stopped.count > 0
    }
}
