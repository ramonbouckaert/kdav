package io.bouckaert.kdav.storage.engine.resource

import io.bouckaert.kdav.storeTest
import io.bouckaert.kdav.testStore
import io.bouckaert.kdav.textProperty
import java.nio.file.Files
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
}
