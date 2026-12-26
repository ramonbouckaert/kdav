package io.bouckaert.kdav.storage.linux

import io.bouckaert.kdav.withTestDirectory
import java.nio.file.FileSystemException
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class UserAttributesTest {
    @Test
    fun `a file without the attribute is not the same as no file`() = withTestDirectory { directory ->
        val file = directory.resolve("a")
        assertFailsWith<FileSystemException> { UserAttributes.read(file, "x") }
        file.writeText("x")
        assertNull(UserAttributes.read(file, "x"))
    }
}
