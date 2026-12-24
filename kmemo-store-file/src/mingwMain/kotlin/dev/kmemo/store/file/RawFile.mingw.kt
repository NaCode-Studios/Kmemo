@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package dev.kmemo.store.file

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.posix.SEEK_END
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fread
import platform.posix.fseek
import platform.posix.ftell
import platform.posix.fwrite
import platform.posix.remove
import platform.posix.rewind
import platform.windows.GetLastError
import platform.windows.MOVEFILE_REPLACE_EXISTING
import platform.windows.MoveFileExA

/** Windows, where `ftell` and `fwrite` are declared with narrower integers than they are on POSIX. */
internal actual object RawFile {

    actual fun readAll(path: String): ByteArray? {
        val file = fopen(path, "rb") ?: return null
        try {
            fseek(file, 0, SEEK_END)
            val length: Int = ftell(file)
            if (length <= 0) return ByteArray(0)
            rewind(file)
            val bytes = ByteArray(length)
            val read = bytes.usePinned { fread(it.addressOf(0), 1u, length.convert(), file) }
            return bytes.copyOf(read.toInt())
        } finally {
            fclose(file)
        }
    }

    actual fun write(path: String, bytes: ByteArray, append: Boolean) {
        val file = fopen(path, if (append) "ab" else "wb") ?: error("cannot open $path for writing")
        try {
            if (bytes.isEmpty()) return
            val written = bytes.usePinned { fwrite(it.addressOf(0), 1u, bytes.size.convert(), file) }
            check(written.toInt() == bytes.size) { "wrote $written of ${bytes.size} bytes to $path" }
        } finally {
            fclose(file)
        }
    }

    actual fun move(from: String, to: String) {
        // The A variant, because `fopen` reads the path as narrow characters too and both have to mean
        // the same file.
        val moved = MoveFileExA(from, to, MOVEFILE_REPLACE_EXISTING.toUInt())
        check(moved != 0) { "cannot move $from to $to (Windows error ${GetLastError()})" }
    }

    actual fun delete(path: String) {
        remove(path)
    }
}
