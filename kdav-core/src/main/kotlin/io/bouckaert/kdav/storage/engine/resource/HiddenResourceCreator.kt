package io.bouckaert.kdav.storage.engine.resource

import io.bouckaert.kdav.storage.Position
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.part.HiddenPlaces
import io.bouckaert.kdav.storage.engine.part.MemberOrdering
import io.bouckaert.kdav.storage.engine.part.ResourceCreator
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileTree
import java.nio.file.Path

/** Gives a resource a hidden name until it is ready. */
internal class HiddenResourceCreator(
    private val files: ResourceFiles,
    private val tree: FileTree,
    private val ordering: MemberOrdering,
    private val hidden: HiddenPlaces,
) : ResourceCreator {
    override fun createFile(target: Path, parent: Entry, position: Position?, prepare: (Path) -> Unit) {
        if (tree.exists(target)) {
            throw StoreException(if (tree.entry(target) == null) Reason.NameNotAllowed else Reason.AlreadyExists)
        }
        hidden.nextTo(target).use { file ->
            tree.createFile(file.path)
            prepare(file.path)
            ordering.placing(parent, target, files.existing(file.path), position) { tree.link(target, file.path) }
        }
    }

    override fun createDirectory(target: Path, parent: Entry, position: Position?, prepare: (Path) -> Unit) {
        // A rename would replace an empty directory.
        if (tree.exists(target)) throw StoreException(Reason.AlreadyExists)
        hidden.nextTo(target).use { directory ->
            tree.createDirectory(directory.path)
            prepare(directory.path)
            ordering.placing(parent, target, files.existing(directory.path), position) {
                tree.move(directory.path, target)
            }
        }
    }
}
