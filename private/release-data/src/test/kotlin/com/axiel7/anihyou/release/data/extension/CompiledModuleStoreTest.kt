package com.axiel7.anihyou.release.data.extension

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CompiledModuleStoreTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun keptModuleReadsBackOnlyForItsDigest() {
        val store = CompiledModuleStore(folder.newFolder("cache"))
        val compiled = ByteArray(4096) { it.toByte() }
        store.write(DIGEST_A, compiled)
        assertArrayEquals(compiled, store.read(DIGEST_A))
        assertNull(store.read(DIGEST_B))
        assertNull(store.read("not-a-digest"))
    }

    @Test fun damagedOrMovedFilesAreDeletedAndNeverServed() {
        val directory = folder.newFolder("damaged")
        val store = CompiledModuleStore(directory)
        store.write(DIGEST_A, ByteArray(512) { 7 })
        val file = directory.listFiles()!!.single()
        val bytes = file.readBytes().also { it[it.size - 1] = 8 }
        file.writeBytes(bytes)
        assertNull(store.read(DIGEST_A))
        assertFalse(file.exists())

        // A file renamed to another digest does not name that digest inside and is refused.
        store.write(DIGEST_A, ByteArray(512) { 7 })
        directory.listFiles()!!.single().renameTo(java.io.File(directory, "$DIGEST_B.cwasm"))
        assertNull(store.read(DIGEST_B))
    }

    @Test fun onlyTheMostRecentModulesAreKept() {
        val directory = folder.newFolder("bounded")
        val store = CompiledModuleStore(directory, keep = 2)
        listOf("1", "2", "3").forEachIndexed { index, value ->
            store.write(value.repeat(64), ByteArray(64) { index.toByte() })
            directory.listFiles()!!.forEach { it.setLastModified(1_000L * (index + 1) + if (it.name.startsWith(value)) 500 else 0) }
        }
        assertEquals(2, directory.listFiles()!!.size)
        assertNull(store.read("1".repeat(64)))
    }

    private companion object {
        val DIGEST_A = "a".repeat(64)
        val DIGEST_B = "b".repeat(64)
    }
}
