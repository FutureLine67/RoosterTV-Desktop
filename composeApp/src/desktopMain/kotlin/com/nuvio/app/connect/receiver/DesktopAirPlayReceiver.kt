package com.nuvio.app.connect.receiver

import com.nuvio.app.connect.ConnectRuntime
import com.nuvio.app.connect.DesktopNativeCast
import com.nuvio.app.core.storage.DesktopStorage
import java.io.File
import java.nio.file.Files
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

data class NativeAirPlayState(
    val active: Boolean = false,
    val message: String = "Stopped. Start receiving only when you want to share this screen.",
    val pin: String? = null,
)

object DesktopAirPlayReceiver {
    private val controller = AirPlayReceiverProcess(
        root = DesktopStorage.cacheDir.resolve("airplay-receiver").toFile(),
        resolveExecutable = { NativeReceiverBundle.resolveExecutable() },
    )
    val state: StateFlow<NativeAirPlayState> get() = controller.state

    init {
        Runtime.getRuntime().addShutdownHook(Thread({ controller.shutdown() }, "airplay-receiver-shutdown"))
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            ConnectReceiverRuntime.state.collect { incoming ->
                if (incoming.activeSession != null && state.value.active) controller.stop()
            }
        }
    }

    fun start() {
        if (ConnectReceiverRuntime.state.value.activeSession != null || ConnectRuntime.handoffActive() || DesktopNativeCast.isActive()) {
            controller.reportUnavailable("End the current RoosterTV Connect session before starting AirPlay receiving.")
            return
        }
        controller.start()
    }

    fun stop() = controller.stop()
}

/** One owned child process, no global UxPlay settings, service installation or shell commands. */
internal class AirPlayReceiverProcess(
    private val root: File,
    private val resolveExecutable: () -> File?,
    private val launchProcess: (List<String>, File) -> Process = { command, directory ->
        ProcessBuilder(command).directory(directory).redirectErrorStream(true).apply {
            val bundledPlugins = File(directory, "lib/gstreamer-1.0")
            if (bundledPlugins.isDirectory) {
                environment()["GST_PLUGIN_PATH"] = bundledPlugins.absolutePath
                environment()["GST_PLUGIN_SYSTEM_PATH"] = ""
            }
            environment()["GST_REGISTRY_FORK"] = "no"
            environment()["GST_REGISTRY"] = File(File(command[2]).parentFile, "gstreamer-registry.bin").absolutePath
            environment()["PATH"] = directory.absolutePath + File.pathSeparator + environment()["PATH"].orEmpty()
        }.start()
    },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val mutableState = MutableStateFlow(NativeAirPlayState())
    val state: StateFlow<NativeAirPlayState> = mutableState.asStateFlow()
    private var generation = 0L
    private var process: Process? = null

    fun reportUnavailable(message: String) = synchronized(lock) {
        if (!mutableState.value.active) mutableState.value = NativeAirPlayState(message = message)
    }

    fun start() {
        val run = synchronized(lock) {
            if (mutableState.value.active) return
            generation += 1
            mutableState.value = NativeAirPlayState(active = true, message = "Starting AirPlay receiver…")
            generation
        }
        scope.launch {
            var session: File? = null
            var child: Process? = null
            try {
                val executable = resolveExecutable()
                    ?: error("AirPlay receiver runtime is not installed. Install UxPlay or use a desktop build that bundles it.")
                check(executable.isFile) { "AirPlay receiver executable is missing." }
                Files.createDirectories(root.toPath())
                session = Files.createTempDirectory(root.toPath(), "session-").toFile()
                val config = File(session, "uxplayrc").apply { writeText("# Managed by RoosterTV; no user-wide settings.\n") }
                val register = File(session, "clients").apply { writeText("") }
                val pin = (1000 + SecureRandom().nextInt(9000)).toString()
                val command = airPlayReceiverCommand(executable, config, register, pin)
                synchronized(lock) {
                    if (run != generation) return@launch
                    child = launchProcess(command, executable.parentFile)
                    process = child
                    mutableState.value = NativeAirPlayState(true, "Starting AirPlay receiver…", pin)
                }
                val owned = checkNotNull(child)
                val listening = AtomicBoolean(false)
                scope.launch {
                    // Output can contain client identifiers or URLs. Never retain or log raw lines.
                    owned.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            if (line.contains("Initialized server socket(s)")) listening.set(true)
                            receiverFailureMessage(line)?.let { message ->
                                synchronized(lock) {
                                    if (run == generation) mutableState.value = NativeAirPlayState(true, message)
                                }
                                owned.destroy()
                            }
                        }
                    }
                }
                val startupDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                while (owned.isAlive && !listening.get() && System.nanoTime() < startupDeadline) delay(50)
                synchronized(lock) {
                    if (run == generation && owned.isAlive && mutableState.value.pin != null) {
                        if (listening.get()) {
                            mutableState.value = NativeAirPlayState(true,
                                "Receiver listening as RoosterTV-Desktop. Choose it in Screen Mirroring on your Apple device.", pin)
                        } else {
                            mutableState.value = NativeAirPlayState(true, "AirPlay receiver did not finish starting. Check discovery service and playback dependencies.")
                            owned.destroy()
                        }
                    }
                }
                val exit = owned.waitFor()
                synchronized(lock) {
                    if (run == generation) {
                        val previous = mutableState.value
                        process = null
                        mutableState.value = NativeAirPlayState(message =
                            if (previous.pin == null) previous.message
                            else "AirPlay receiver stopped (exit $exit). Check discovery service and network access, then retry.")
                    }
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (error: Exception) {
                synchronized(lock) {
                    if (run == generation) {
                        process = null
                        // Only our known diagnostic strings are displayed, not paths/stream URLs from a library.
                        mutableState.value = NativeAirPlayState(message = when {
                            error is IllegalStateException -> error.message ?: "AirPlay receiver could not start."
                            else -> "AirPlay receiver could not start. Check the bundled runtime and its dependencies."
                        })
                    }
                }
            } finally {
                child?.let(::terminateReceiverProcess)
                // This directory was created by this invocation, never a caller-provided deletion target.
                if (child?.isAlive != true) session?.deleteRecursively()
            }
        }
    }

    fun stop() {
        val (run, owned) = synchronized(lock) {
            generation += 1
            val current = process
            mutableState.value = if (current != null) NativeAirPlayState(true, "Stopping AirPlay receiver…") else NativeAirPlayState()
            generation to current
        }
        owned?.let {
            scope.launch {
                terminateReceiverProcess(it)
                synchronized(lock) {
                    if (run == generation) {
                        if (!it.isAlive) {
                            process = null
                            mutableState.value = NativeAirPlayState()
                        } else {
                            mutableState.value = NativeAirPlayState(true, "The AirPlay receiver has not stopped. Try Stop again.")
                        }
                    }
                }
            }
        }
    }

    fun shutdown() {
        val owned = synchronized(lock) {
            generation += 1
            process.also { process = null }
        }
        owned?.let(::terminateReceiverProcess)
    }
}

internal fun airPlayReceiverCommand(executable: File, config: File, register: File, pin: String): List<String> {
    require(pin.matches(Regex("[0-9]{4}")))
    return listOf(executable.absolutePath, "-rc", config.absolutePath, "-n", "RoosterTV-Desktop",
        "-nh", "-pin", pin, "-reg", register.absolutePath, "-key", File(config.parentFile, "receiver-key").absolutePath)
}

internal fun receiverFailureMessage(line: String): String? {
    val lower = line.lowercase()
    return when {
        lower.contains("dnssd") && (lower.contains("failed") || lower.contains("error")) ||
            lower.contains("bonjour") && lower.contains("not") ||
            lower.contains("avahi") && (lower.contains("failed") || lower.contains("error")) ->
            "AirPlay discovery could not start. Install or start Bonjour on Windows, or Avahi on Linux."
        lower.contains("address already in use") || lower.contains("failed to bind") ->
            "AirPlay ports are in use. Stop the other receiver and retry."
        lower.contains("missing plugin") || lower.contains("no element") ->
            "An AirPlay playback dependency is missing. Reinstall the receiver runtime."
        else -> null
    }
}

internal fun terminateReceiverProcess(process: Process) {
    if (!process.isAlive) return
    process.destroy()
    if (!process.waitFor(2, TimeUnit.SECONDS)) {
        process.destroyForcibly()
        process.waitFor(2, TimeUnit.SECONDS)
    }
}
