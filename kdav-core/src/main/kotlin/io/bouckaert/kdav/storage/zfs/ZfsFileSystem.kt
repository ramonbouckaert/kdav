package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.SystemUser
import io.bouckaert.kdav.storage.filesystem.DirectoryWatcher
import io.bouckaert.kdav.storage.filesystem.ExtendedAttributes
import io.bouckaert.kdav.storage.filesystem.FileContents
import io.bouckaert.kdav.storage.filesystem.FilePermissions
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.filesystem.FileTree
import io.bouckaert.kdav.storage.filesystem.Identity
import io.bouckaert.kdav.storage.linux.Inotify
import io.bouckaert.kdav.storage.linux.PosixPermissions
import io.bouckaert.kdav.storage.linux.SystemError
import io.bouckaert.kdav.storage.linux.ThreadIdentity
import io.bouckaert.kdav.storage.linux.ThreadUser
import io.bouckaert.kdav.storage.linux.UserAttributes
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.NoSuchFileException

/** ZFS on Linux, for a Linux [user], or if that is null, for the one that runs this process. */
internal class ZfsFileSystem(user: SystemUser?, private val names: StoredNames) :
    FileSystem,
    Identity by ThreadIdentity(user),
    FileTree by ZfsFileTree(names),
    FileContents by ZfsFileContents {
    override val attributes: ExtendedAttributes get() = UserAttributes
    override val permissions: FilePermissions = PosixPermissions(user)
    override val watcher: DirectoryWatcher get() = Inotify

    override fun actingAs(user: SystemUser?): FileSystem {
        require(user == null || ThreadUser.canBe(user)) { "kdav must be run by root to act as other Linux users" }
        return ZfsFileSystem(user?.takeIf { it.id != SystemUser.process.id }, names)
    }

    override fun reasonFor(e: IOException): Reason = when {
        e is NoSuchFileException -> Reason.NotFound
        e is FileAlreadyExistsException -> Reason.AlreadyExists
        e is AccessDeniedException || SystemError.NotPermitted.isCauseOf(e) -> Reason.NotPermitted
        SystemError.QuotaExceeded.isCauseOf(e) -> Reason.QuotaExceeded
        SystemError.NoSpaceLeft.isCauseOf(e) -> Reason.DiskFull
        SystemError.ArgumentListTooLong.isCauseOf(e) -> Reason.InsufficientStorage // an attribute over 64K
        SystemError.NameTooLong.isCauseOf(e) -> Reason.NameTooLong
        else -> Reason.Forbidden
    }
}
