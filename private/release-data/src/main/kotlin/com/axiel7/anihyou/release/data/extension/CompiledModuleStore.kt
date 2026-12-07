package com.axiel7.anihyou.release.data.extension

import java.io.File
import java.security.MessageDigest

/**
 * Compiled extension modules, kept so that a new runtime process loads one in about a millisecond instead of compiling
 * it again. The directory is meant to be the app's code cache: Android never backs it up and clears it on every app
 * update, so a kept module never outlives the runtime build that made it. Each file names the module digest it was
 * compiled from and carries the SHA-256 of its bytes; a file that does not match is deleted and the module compiles.
 * The runtime itself also refuses a compiled module of another Wasmtime version or configuration.
 */
internal class CompiledModuleStore(private val directory: File, private val keep: Int = 4) {
    private val lock = Any()

    fun read(moduleDigest: String): ByteArray? = synchronized(lock) {
        if (!DIGEST.matches(moduleDigest)) return null
        val file = file(moduleDigest)
        if (!file.isFile || file.length() !in HEADER_BYTES.toLong()..MAX_BYTES) return null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        val payload = bytes.copyOfRange(HEADER_BYTES, bytes.size)
        val intact = bytes.copyOfRange(0, MAGIC.size).contentEquals(MAGIC) &&
            bytes.copyOfRange(MAGIC.size, MAGIC.size + 32).decodeToString() == moduleDigest.take(32) &&
            bytes.copyOfRange(MAGIC.size + 32, HEADER_BYTES).contentEquals(sha256(payload)) && payload.isNotEmpty()
        if (!intact) {
            file.delete()
            return null
        }
        file.setLastModified(System.currentTimeMillis())
        payload
    }

    fun write(moduleDigest: String, compiled: ByteArray) = synchronized(lock) {
        require(DIGEST.matches(moduleDigest) && compiled.isNotEmpty() && compiled.size <= MAX_BYTES - HEADER_BYTES)
        require(directory.isDirectory || directory.mkdirs())
        val temporary = File(directory, "$moduleDigest.tmp")
        temporary.outputStream().use { out ->
            out.write(MAGIC)
            out.write(moduleDigest.take(32).encodeToByteArray())
            out.write(sha256(compiled))
            out.write(compiled)
            out.fd.sync()
        }
        require(temporary.renameTo(file(moduleDigest)))
        // Old versions of an extension are not needed again once it updated: keep only the most recent few.
        directory.listFiles { candidate -> candidate.name.endsWith(SUFFIX) }.orEmpty()
            .sortedByDescending { it.lastModified() }.drop(keep).forEach { it.delete() }
    }

    private fun file(moduleDigest: String) = File(directory, moduleDigest + SUFFIX)

    private companion object {
        val DIGEST = Regex("[0-9a-f]{64}")
        val MAGIC = "AREXCMP1".encodeToByteArray()
        const val HEADER_BYTES = 8 + 32 + 32
        const val MAX_BYTES = 64L * 1024 * 1024
        const val SUFFIX = ".cwasm"

        fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
    }
}
