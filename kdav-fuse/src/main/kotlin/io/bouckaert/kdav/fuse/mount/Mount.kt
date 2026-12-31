package io.bouckaert.kdav.fuse.mount

import io.bouckaert.kdav.fuse.file.RemoteFiles
import org.cryptomator.jfuse.api.Fuse
import org.cryptomator.jfuse.api.FuseMountFailedException
import java.nio.file.Path

/** Shows [files] in a folder of this computer, until this is closed or somebody unmounts it. */
internal class Mount(
    private val files: RemoteFiles,
    private val identity: Identity = Identity.current(),
) : AutoCloseable {
    private val fuse: Fuse = Fuse.builder().run {
        val libfuse = findLibfuse() ?: throw FuseMountFailedException("libfuse 3 is not installed")
        setLibraryPath(libfuse)
        build(KdavOperations(errno(), files, identity, Log(), findCaller(libfuse)))
    }

    /** Starts to show them in [folder], as the file system [name] with more [options] of libfuse. */
    fun start(folder: Path, name: String, options: List<String> = emptyList()) {
        // For a second, the kernel does not ask again. What comes later in the list counts.
        val defaults = listOf(
            "fsname=${name.replace("\\", "\\\\").replace(",", "\\,")}", "subtype=kdav", "default_permissions",
            "attr_timeout=1", "entry_timeout=1", "negative_timeout=1",
        )
        fuse.mount("kdav-fuse", folder, "-o", (defaults + options).joinToString(","))
    }

    fun awaitEnd() = fuse.awaitEnd()

    override fun close() {
        // Before, because programs can still see if it fails, and after, because they can write until then.
        files.settle()
        fuse.close()
        files.close()
    }
}
