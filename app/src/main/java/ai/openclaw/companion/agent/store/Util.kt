package ai.openclaw.companion.agent.store

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

internal fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(Charsets.UTF_8))

internal fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/** Writes through a temp file in the same folder, so a reader never sees half a file. */
internal fun writeAtomically(target: File, bytes: ByteArray) {
    val dir = target.absoluteFile.parentFile ?: throw java.io.IOException("No folder for ${target.path}")
    if (!dir.isDirectory) dir.mkdirs()
    val tmp = File(dir, ".${target.name}.tmp")
    tmp.writeBytes(bytes)
    try {
        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } catch (e: AtomicMoveNotSupportedException) {
        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}

/** One line, collapsed whitespace, at most [max] characters. */
internal fun oneLine(text: String, max: Int): String {
    val flat = text.replace(Regex("\\s+"), " ").trim()
    return if (flat.length <= max) flat else flat.take(max - 1).trimEnd() + "…"
}
