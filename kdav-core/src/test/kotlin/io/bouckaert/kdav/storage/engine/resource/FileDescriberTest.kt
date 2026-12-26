package io.bouckaert.kdav.storage.engine.resource

import io.bouckaert.kdav.changedStore
import io.bouckaert.kdav.storage.filesystem.ExtendedAttributes
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.metadata.Schema
import io.bouckaert.kdav.storeTest
import io.bouckaert.kdav.testFileSystem
import io.bouckaert.kdav.testStore
import io.bouckaert.kdav.textProperty
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.io.path.deleteIfExists
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class FileDescriberTest {
    @Test
    fun `an ID stays with the file, whatever another program does`() = storeTest {
        put("x")
        val id = store.find(file)!!.id
        store.updateProperties(file) { textProperty("p", "1") }
        assertEquals(0, ProcessBuilder("cp", "-a", "a", "copy").directory(directory.toFile()).start().waitFor())
        assertNotEquals(id, store.find(path("copy"))!!.id)
        Files.move(directory.resolve("a"), directory.resolve("renamed"))
        assertEquals(id, testStore(directory).find(path("renamed"))!!.id)
        put("y")
        assertNotEquals(id, store.find(file)!!.id)
    }

    @Test
    fun `an ID is not given for something else that has taken the path`() = storeTest {
        val resource = put("x").resource
        val replaced = store.find(file)!!
        Files.delete(directory.resolve("a"))
        assertNull(resource.id)
        put("y")
        assertNull(replaced.id)
    }

    @Test
    fun `an ID is not given for something that is deleted while that is read`() = storeTest {
        put("x")
        val real = testFileSystem()
        val store = changedStore(directory, object : FileSystem by real {
            override fun id(path: Path): UUID? = real.id(path).also { path.deleteIfExists() }
        })
        assertNull(store.find(file)!!.id)
    }

    @Test
    fun `an attribute that is removed while the others are read is left out`() = storeTest {
        put("x")
        store.updateProperties(file) { textProperty("p", "1") }
        val real = testFileSystem()
        val store = changedStore(directory, object : FileSystem by real {
            override val attributes = object : ExtendedAttributes by real.attributes {
                override fun read(path: Path, name: String): ByteArray? {
                    if (name == Schema.properties.name) real.attributes.replace(path, name, null)
                    return real.attributes.read(path, name)
                }
            }
        })
        val resource = store.find(file)!!
        assertEquals(emptyMap(), resource.properties)
        assertEquals(1, resource.length)
    }
}
