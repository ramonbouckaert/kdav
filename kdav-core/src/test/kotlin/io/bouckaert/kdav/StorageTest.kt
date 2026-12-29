package io.bouckaert.kdav

import io.bouckaert.kdav.storage.ResourcePath
import java.nio.file.Path
import kotlin.test.AfterTest

/** Tests that all need the same store or files, in a [directory] of their own on ZFS. The others use [storeTest]. */
abstract class StorageTest {
    protected val directory: Path = createTestDirectory()

    @AfterTest
    fun cleanUp() = deleteTestDirectory(directory)

    protected fun path(name: String): ResourcePath = ResourcePath(name.split('/'))
}
