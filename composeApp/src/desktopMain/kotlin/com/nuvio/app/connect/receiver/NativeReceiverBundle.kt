package com.nuvio.app.connect.receiver

import com.nuvio.app.core.storage.DesktopStorage
import java.io.File
import java.io.InputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.zip.ZipInputStream

internal object NativeReceiverBundle {
    @Synchronized
    fun resolveExecutable(): File? {
        System.getenv("ROOSTERTV_UXPLAY")?.takeIf { it.isNotBlank() }?.let {
            return File(it).takeIf(File::isFile)
                ?: error("The configured AirPlay receiver executable is missing.")
        }
        val os = System.getProperty("os.name").lowercase()
        val arch = System.getProperty("os.arch").lowercase()
        if (!os.contains("win")) {
            return listOf("/opt/homebrew/bin/uxplay", "/usr/local/bin/uxplay", "/usr/bin/uxplay")
                .map(::File).firstOrNull { it.isFile && it.canExecute() }
        }
        if (arch !in setOf("amd64", "x86_64")) return null
        val resource = "/native-receiver/windows-x64.zip"
        val digest = javaClass.getResourceAsStream("$resource.sha256")?.bufferedReader()?.use { it.readText().trim() }
            ?: return null
        check(digest.matches(Regex("[a-fA-F0-9]{64}"))) { "AirPlay runtime manifest is invalid." }
        val root = DesktopStorage.cacheDir.resolve("native-receiver")
        Files.createDirectories(root)
        FileChannel.open(root.resolve("extract.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            channel.lock().use {
                val target = root.resolve(digest.lowercase())
                val executable = target.resolve("uxplay.exe").toFile()
                if (Files.isRegularFile(target.resolve("complete")) && executable.isFile) return executable
                val stream = javaClass.getResourceAsStream(resource) ?: return null
                val staging = Files.createTempDirectory(root, "extract-")
                try {
                    stream.use { extractVerifiedReceiver(it, digest, staging) }
                    check(Files.isRegularFile(staging.resolve("uxplay.exe"))) { "AirPlay runtime has no receiver executable." }
                    Files.writeString(staging.resolve("complete"), digest)
                    // A failed earlier extraction never becomes the cache target.
                    check(!Files.exists(target)) { "AirPlay runtime cache is incomplete; remove its cache and retry." }
                    Files.move(staging, target)
                    return executable
                } finally {
                    staging.toFile().deleteRecursively()
                }
            }
        }
    }
}

/** Verify before extracting, and constrain every archive entry to the newly created directory. */
internal fun extractVerifiedReceiver(input: InputStream, expectedSha256: String, destination: Path) {
    val archive = Files.createTempFile(destination.parent, "receiver-", ".zip")
    try {
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newOutputStream(archive).use { output ->
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                check(total <= 512L * 1024 * 1024) { "AirPlay runtime archive is too large." }
                digest.update(buffer, 0, count)
                output.write(buffer, 0, count)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        check(actual.equals(expectedSha256, ignoreCase = true)) { "AirPlay runtime checksum does not match." }
        val root = destination.toAbsolutePath().normalize()
        var expanded = 0L
        ZipInputStream(Files.newInputStream(archive)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name.replace('\\', '/')
                check(!name.contains(':') && !name.startsWith('/')) { "Invalid AirPlay runtime archive entry." }
                val target = root.resolve(name).normalize()
                check(target.startsWith(root) && target != root) { "AirPlay runtime archive path escaped its directory." }
                if (entry.isDirectory) {
                    Files.createDirectories(target)
                } else {
                    Files.createDirectories(target.parent)
                    Files.newOutputStream(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val count = zip.read(buffer)
                            if (count < 0) break
                            expanded += count
                            check(expanded <= 2L * 1024 * 1024 * 1024) { "AirPlay runtime expands beyond its limit." }
                            output.write(buffer, 0, count)
                        }
                    }
                }
                zip.closeEntry()
            }
        }
    } finally {
        Files.deleteIfExists(archive)
    }
}
