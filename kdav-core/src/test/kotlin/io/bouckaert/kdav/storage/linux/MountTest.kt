package io.bouckaert.kdav.storage.linux

import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

class MountTest {
    /** Somebody can mount anything on the same computer. None of that may stop kdav from serving its own files. */
    @Test
    fun `mounts can have any name`() {
        val content = """
            36 35 98:0 / /tank/a\040b rw,noatime master:1 - zfs tank/a\040b rw,xattr,caseinsensitive
            37 35 98:1 /sub /mnt/caf$LATIN rw - ext4 /dev/sda1 rw
            38 35 98:2 / /mnt/grün - tmpfs none rw

        """.trimIndent()
        val latin = 0xe9.toByte()
        val bytes = content.split(LATIN).map { it.toByteArray() }.reduce { all, part -> all + latin + part }
        val (zfs, other, tmpfs) = Mount.parse(bytes)
        assertEquals("tank/a b" to Path.of("/tank/a b"), zfs.source to zfs.point)
        assertEquals("zfs" to listOf("rw", "xattr", "caseinsensitive"), zfs.type to zfs.options)
        assertEquals("/sub" to Path.of("/mnt/caf\uFFFD"), other.root to other.point)
        assertEquals(Path.of("/mnt/grün"), tmpfs.point)
    }

    private companion object {
        /** Stands for a letter as it was written before there was UTF-8. */
        const val LATIN = "<latin>"
    }
}
