package io.bouckaert.kdav.storage.linux

import io.bouckaert.kdav.storage.filesystem.ExtendedAttributes
import java.nio.ByteBuffer
import java.nio.file.AccessDeniedException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.UserDefinedFileAttributeView

/** The extended attributes in Linux's `user.` namespace, which is left out of their names here. */
internal object UserAttributes : ExtendedAttributes {
    /** In Linux, for one extended attribute. */
    private const val MAX_SIZE = 64 * 1024

    override fun names(path: Path): List<String> = viewOf(path).list()

    override fun read(path: Path, name: String): ByteArray? {
        val view = viewOf(path)
        return try {
            try {
                view.read(name, view.size(name))
            } catch (_: FileSystemException) {
                view.read(name, MAX_SIZE) // it may have become longer since its size was read
            }
        } catch (e: FileSystemException) {
            if (SystemError.NoData.isCauseOf(e)) null else throw e
        }
    }

    private fun UserDefinedFileAttributeView.read(name: String, capacity: Int): ByteArray {
        val buffer = ByteBuffer.allocate(capacity)
        read(name, buffer)
        return buffer.array().copyOf(buffer.position())
    }

    override fun replace(path: Path, name: String, value: ByteArray?) {
        val view = viewOf(path)
        try {
            if (value != null) view.write(name, ByteBuffer.wrap(value)) else if (name in view.list()) view.delete(name)
        } catch (e: AccessDeniedException) {
            // Java also needs permission to read the file, which the user may not have.
            try {
                NativeCalls.replaceAttribute(path, "user.$name", value)
            } catch (_: IllegalCallerException) {
                throw e
            }
        }
    }

    private fun viewOf(path: Path) =
        Files.getFileAttributeView(path, UserDefinedFileAttributeView::class.java, NOFOLLOW_LINKS)
}
