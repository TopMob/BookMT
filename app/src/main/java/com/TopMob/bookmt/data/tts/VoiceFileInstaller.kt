package com.TopMob.bookmt.data.tts

import okio.FileSystem
import okio.Path.Companion.toOkioPath
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream

/** Called under the backend extraction lock. Only the final marker publishes a complete revision. */
internal fun installVoiceFiles(
    directory: File,
    revision: String,
    lengths: Map<String, Long>,
    availableBytes: () -> Long?,
    reserve: (FileDescriptor, Long) -> Unit,
    open: (String) -> InputStream,
) {
    require(revision.isNotBlank() && lengths.isNotEmpty() && lengths.values.all { it > 0 })
    check(directory.isDirectory || directory.mkdirs()) { "Cannot create voice storage" }
    val marker = File(directory, ".ready")
    val current = marker.isFile && marker.readText().trim() == revision
    val pending = lengths.filter { (name, size) ->
        val target = File(directory, name)
        !current || !target.isFile || target.length() != size
    }
    if (pending.isEmpty()) return

    val markerPart = File(directory, ".ready.part")
    markerPart.delete()
    lengths.keys.forEach { File(directory, "$it.part").delete() }
    // A replacement occupies space beside its old file until the atomic rename.
    var growth = 0L
    var required = 0L
    for ((name, size) in pending) {
        required = maxOf(required, growth + size)
        growth += size - File(directory, name).length()
    }
    // Some volumes do not expose quotas or preallocation. A checked write still works there.
    val available = try { availableBytes() } catch (_: IOException) { null }
    if (available != null && available < required) throw IOException("Insufficient space for offline voices")

    if (!current && marker.exists() && !marker.delete()) throw IOException("Cannot reset voice revision")
    for ((name, size) in pending) {
        val part = File(directory, "$name.part")
        try {
            FileOutputStream(part).use { output ->
                try {
                    reserve(output.fd, size)
                } catch (_: IOException) {
                    // Unsupported allocation or space changed after preflight. Verify actual I/O below.
                }
                val written = open(name).use { it.copyTo(output, 256 * 1024) }
                if (written != size) throw IOException("Incomplete voice file: $name")
                output.fd.sync()
            }
            if (part.length() != size) throw IOException("Cannot install voice file: $name")
            FileSystem.SYSTEM.atomicMove(part.toOkioPath(), File(directory, name).toOkioPath())
        } finally {
            part.delete()
        }
    }
    if (!current) {
        try {
            markerPart.writeText(revision)
            FileSystem.SYSTEM.atomicMove(markerPart.toOkioPath(), marker.toOkioPath())
        } finally {
            markerPart.delete()
        }
    }
}
