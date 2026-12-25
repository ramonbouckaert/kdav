package io.bouckaert.kdav.storage.engine.tree

import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.part.LockTransfer
import io.bouckaert.kdav.storage.filesystem.FileTree
import java.io.IOException
import java.nio.file.Path

/** What moving a resource has in common with giving it another path. */
internal class Renaming(
    private val files: ResourceFiles,
    private val tree: FileTree,
    private val transfer: LockTransfer,
    private val removal: Removal,
) {
    fun find(source: Path, target: Path): Rename =
        Rename(files.existing(source), target, tree.entry(target), files.existing(target.parent))

    /** Fails if the target is something that is not a resource, or on a different dataset from the source. */
    fun requireAvailable(rename: Rename) {
        if (rename.replaced == null && tree.exists(rename.target)) throw StoreException(Reason.NameNotAllowed)
        if (rename.source.device != rename.parent.device) throw StoreException(Reason.DifferentDataset)
    }

    /** Runs [place], which puts something new at the target. If that fails, what was there comes back. */
    fun replacing(rename: Rename, place: () -> Unit) {
        val replaced = rename.replaced ?: return place()
        if (rename.replacesFile) return transfer.unlinking(replaced, place)
        val aside = files.temporarySibling(rename.target)
        tree.move(rename.target, aside)
        try {
            place()
        } catch (e: IOException) {
            tree.move(aside, rename.target)
            throw e
        }
        removal.discard(aside)
    }
}
