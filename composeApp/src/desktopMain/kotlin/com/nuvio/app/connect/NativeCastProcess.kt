package com.nuvio.app.connect

import java.io.BufferedWriter
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** Private inherited pipes, never a network-accessible control endpoint. */
internal class NativeCastProcess(private val onEvent: (JsonObject) -> Unit) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val nextId = AtomicLong()
    private data class Pending(val generation: Long, val result: CompletableDeferred<JsonObject>)
    private val pending = ConcurrentHashMap<Long, Pending>()
    private val processLock = Any()
    @Volatile private var child: Process? = null
    private var input: BufferedWriter? = null
    @Volatile private var generation = 0L

    /** Reject callbacks queued by an earlier helper after a replacement started. */
    fun isCurrentEvent(event: JsonObject): Boolean = event["generation"]?.jsonPrimitive?.longOrNull == generation

    suspend fun request(action: String, fields: Map<String, kotlinx.serialization.json.JsonElement> = emptyMap()): JsonObject =
        lock.withLock {
            withContext(Dispatchers.IO) {
                ensureStarted()
                val id = nextId.incrementAndGet()
                val response = CompletableDeferred<JsonObject>()
                pending[id] = Pending(generation, response)
                try {
                    val payload = JsonObject(fields + mapOf("id" to JsonPrimitive(id), "action" to JsonPrimitive(action)))
                    input!!.apply { write(payload.toString()); newLine(); flush() }
                    val result = withTimeout(30_000L) { response.await() }
                    if (result["ok"]?.jsonPrimitive?.booleanOrNull != true) {
                        throw IllegalStateException(result["message"]?.jsonPrimitive?.contentOrNull ?: "The receiver rejected the operation.")
                    }
                    result
                } finally {
                    pending.remove(id)
                }
            }
        }

    private fun ensureStarted() = synchronized(processLock) {
        if (child?.isAlive == true) return@synchronized
        val executable = extractRuntime()
        val process = ProcessBuilder(executable.toString()).directory(executable.parent.toFile()).start()
        child = process
        val processGeneration = ++generation
        input = process.outputStream.bufferedWriter(Charsets.UTF_8)
        scope.launch {
            // Library diagnostics may contain provider URLs; do not store or display them.
            process.errorStream.use { stream -> val buffer = ByteArray(4096); while (stream.read(buffer) >= 0) { } }
        }
        scope.launch {
            try {
                process.inputStream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                    lines.forEach { line ->
                        if (line.length > 65_536) error("Invalid native sender response.")
                        val value = Json.parseToJsonElement(line).jsonObject
                        val id = value["id"]?.jsonPrimitive?.longOrNull
                        if (id != null) {
                            pending[id]?.takeIf { it.generation == processGeneration }?.result?.complete(value)
                        } else if (child === process) {
                            onEvent(JsonObject(value + ("generation" to JsonPrimitive(processGeneration))))
                        }
                    }
                }
            } catch (_: Exception) {
                // Deliberately do not forward raw transport errors or stream addresses.
            } finally {
                val failure = IllegalStateException("The native casting service stopped. Reopen the device picker to reconnect.")
                pending.values.filter { it.generation == processGeneration }.forEach { it.result.completeExceptionally(failure) }
                synchronized(processLock) {
                    if (child === process) onEvent(JsonObject(mapOf(
                        "event" to JsonPrimitive("closed"), "message" to JsonPrimitive(failure.message),
                        "generation" to JsonPrimitive(processGeneration),
                    )))
                }
            }
        }
    }

    fun close() {
        val process = child ?: return
        // Closing stdin asks the helper to release library sessions; hard-stop at application exit.
        runCatching { input?.close() }
        if (!process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) process.destroyForcibly()
        child = null
    }

    companion object {
        private const val RESOURCE = "/native/casting/runtime.zip"
        private val runtimeLock = Any()
        private fun overrideExecutable(): Path? = System.getProperty("roostertv.cast.helper")
            ?.takeIf { it.isNotBlank() }?.let { Path.of(it).toAbsolutePath().normalize() }

        fun isAvailable(): Boolean = overrideExecutable()?.let { Files.isRegularFile(it) }
            ?: (NativeCastProcess::class.java.getResource(RESOURCE) != null)

        private fun extractRuntime(): Path = synchronized(runtimeLock) {
            overrideExecutable()?.let {
                require(Files.isRegularFile(it)) { "Configured native casting helper is missing." }
                return@synchronized it
            }
            val resource = NativeCastProcess::class.java.getResource(RESOURCE)
                ?: error("This build does not include the native casting runtime.")
            val hash = MessageDigest.getInstance("SHA-256")
            resource.openStream().use { stream ->
                val buffer = ByteArray(65536)
                while (true) { val size = stream.read(buffer); if (size < 0) break; hash.update(buffer, 0, size) }
            }
            val version = hash.digest().joinToString("") { "%02x".format(it) }.take(24)
            val base = Path.of(System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home"), "RoosterTV", "native-cast")
            Files.createDirectories(base)
            val directory = base.resolve(version)
            val name = if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) "rooster-cast.exe" else "rooster-cast"
            val executable = directory.resolve(name)
            if (Files.isRegularFile(executable) && Files.exists(directory.resolve(".ready"))) return@synchronized executable
            val temporary = Files.createTempDirectory(base, "extract-")
            try {
                ZipInputStream(resource.openStream()).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        val destination = checkedEntryPath(temporary, entry.name)
                        if (entry.isDirectory) Files.createDirectories(destination) else {
                            Files.createDirectories(destination.parent)
                            Files.copy(zip, destination, StandardCopyOption.REPLACE_EXISTING)
                        }
                    }
                }
                check(Files.isRegularFile(temporary.resolve(name))) { "The native casting runtime is incomplete." }
                temporary.resolve(name).toFile().setExecutable(true, true)
                Files.writeString(temporary.resolve(".ready"), version)
                if (!Files.exists(directory)) Files.move(temporary, directory)
                check(Files.isRegularFile(executable)) { "The native casting runtime could not be prepared." }
                executable
            } finally {
                check(temporary.toAbsolutePath().normalize().startsWith(base.toAbsolutePath().normalize()))
                if (Files.exists(temporary)) temporary.toFile().deleteRecursively()
            }
        }

        internal fun checkedEntryPath(root: Path, name: String): Path {
            val target = root.resolve(name).normalize()
            require(target.startsWith(root) && target != root && !name.contains('\\')) { "Invalid native runtime archive." }
            return target
        }
    }
}
