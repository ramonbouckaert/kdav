package io.bouckaert.kdav.storage.linux

import io.bouckaert.kdav.storage.Access
import io.bouckaert.kdav.storage.Grantee
import io.bouckaert.kdav.storage.Permissions
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.SystemUser
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FilePermissions
import java.io.IOException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Permission bits and POSIX ACLs, for a Linux [user], or if that is null, for the one that runs this process. */
internal class PosixPermissions(private val user: SystemUser?) : FilePermissions {
    private val userId: Int by lazy { user?.id ?: ownerOf(Path.of("/proc/self/")) }

    override fun allows(entry: Entry, access: Access): Boolean =
        isAllowed(entry.path, PosixAcl.bits(access, entry.isDirectory))

    override fun canChange(directory: Path): Boolean =
        isAllowed(directory, PosixAcl.bits(Access.Write, isDirectory = true))

    /** Whether the user has the permission [bits] (read 4, write 2, execute 1). */
    private fun isAllowed(path: Path, bits: Int): Boolean {
        if (user != null) return NativeCalls.isAllowed(path, bits)
        // Java can say only for the user that runs the process.
        return (bits and 4 == 0 || Files.isReadable(path)) && (bits and 2 == 0 || Files.isWritable(path)) &&
            (bits and 1 == 0 || Files.isExecutable(path))
    }

    override fun isOwn(entry: Entry): Boolean = userId == entry.owner || userId == 0

    override fun isStuck(entry: Entry): Boolean {
        val directory = entry.path.parent
        val mode = Files.getAttribute(directory, "unix:mode", NOFOLLOW_LINKS) as Int
        return mode and STICKY != 0 && !isOwn(entry) && userId != ownerOf(directory)
    }

    private fun ownerOf(path: Path) = Files.getAttribute(path, "unix:uid") as Int

    override fun of(entry: Entry): Permissions? = try {
        Permissions(entry.owner, entry.group, aclOf(entry).permissions(entry.isDirectory))
    } catch (_: FileSystemException) {
        null
    } catch (_: IllegalCallerException) {
        null // the application does not allow native calls
    }

    private fun aclOf(entry: Entry): PosixAcl =
        storedAcl(entry) ?: PosixAcl.ofMode(entry.mode)

    private fun storedAcl(entry: Entry): PosixAcl? =
        NativeCalls.attribute(entry.path, ACL)?.let { PosixAcl.parse(it) }

    override fun replace(entry: Entry, permissions: Map<Grantee, Set<Access>>) =
        replace(entry, aclOf(entry).with(permissions, entry.isDirectory))

    /** ZFS gives whatever is created in a directory the default ACL of that directory. */
    private fun replace(entry: Entry, acl: PosixAcl) {
        val content = acl.toByteArray()
        val previous = if (entry.isDirectory) NativeCalls.attribute(entry.path, DEFAULT_ACL) else null
        if (entry.isDirectory) {
            val forMembers = acl.forMembers(entry.owner, entry.group)
            NativeCalls.replaceAttribute(entry.path, DEFAULT_ACL, forMembers.toByteArray())
        }
        try {
            if (NativeCalls.replaceAttribute(entry.path, ACL, content)) return
        } catch (e: IOException) {
            if (entry.isDirectory) NativeCalls.replaceAttribute(entry.path, DEFAULT_ACL, previous)
            throw e
        }
        // The dataset does not have acltype=posix.
        if (!acl.isMinimal) throw StoreException(Reason.NamedPermissionsNotSupported)
        setMode(entry.path, entry.mode and SPECIAL_BITS or acl.mode)
    }

    override fun setExecutable(file: Entry, isExecutable: Boolean) {
        if (file.isExecutable == isExecutable) return
        // Taking it away needs no more than the mode, because in an ACL that sets the mask.
        if (!isExecutable) return setMode(file.path, file.mode and EXECUTE_BITS.inv())
        val acl = try {
            storedAcl(file)
        } catch (_: IllegalCallerException) {
            null // the application does not allow native calls
        }
        if (acl != null) replace(file, acl.executable())
        else setMode(file.path, file.mode and SPECIAL_BITS or PosixAcl.ofMode(file.mode).executable().mode)
    }

    override fun restoreExecutable(file: Entry) = setMode(file.path, file.mode)

    private fun setMode(path: Path, mode: Int) {
        Files.setAttribute(path, "unix:mode", mode)
    }

    private companion object {
        /** The bit in a directory's mode that restricts deletion. */
        const val STICKY = 0x200

        /** The bits in a mode that are not permissions: that one, and those that set the user and group. */
        const val SPECIAL_BITS = 0xE00

        /** The bits in a mode that let the owner, the group and everybody else execute a file. */
        const val EXECUTE_BITS = 0x49

        /** The attributes that hold a file's ACL, and the one that new files in a directory get. */
        const val ACL = "system.posix_acl_access"
        const val DEFAULT_ACL = "system.posix_acl_default"
    }
}
