package io.bouckaert.kdav.storage.engine.version

import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.metadata.Metadata
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.file.attribute.FileTime
import java.security.MessageDigest

/** The same for two states of a file only if their content and [metadata] are the same. */
internal fun fingerprint(entry: Entry, metadata: Metadata): String = hash {
    writeLong(entry.inode)
    writeTime(entry.created) // ZFS can use an inode number again
    writeLong(entry.size)
    writeTime(entry.modified)
    for ((name, value) in metadata.attributes.toSortedMap()) {
        writeUTF(name)
        writeInt(value.size)
        write(value)
    }
}

internal fun DataOutputStream.writeTime(time: FileTime) = time.toInstant().let {
    writeLong(it.epochSecond)
    writeInt(it.nano)
}

internal fun hash(write: DataOutputStream.() -> Unit): String {
    val content = ByteArrayOutputStream()
    DataOutputStream(content).write()
    return MessageDigest.getInstance("SHA-256").digest(content.toByteArray()).toHexString().take(32)
}
