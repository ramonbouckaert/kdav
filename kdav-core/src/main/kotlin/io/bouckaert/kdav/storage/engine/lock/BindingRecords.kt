package io.bouckaert.kdav.storage.engine.lock

import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.operation.Coordinator
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.metadata.MetadataStore
import io.bouckaert.kdav.storage.metadata.Schema

/** Records the paths of files that have several, as far as locks need them. */
internal class BindingRecords(
    private val files: ResourceFiles,
    private val metadata: MetadataStore,
    private val coordinator: Coordinator,
) {
    /**
     * Records that [file] is at [path], or is about to be. That lets a lock on a collection which [path] is in
     * protect the file everywhere, so it has to be done for every file with several paths that is in one.
     */
    fun add(file: Entry, path: ResourcePath): Unit = coordinator.record {
        val recorded = metadata.of(file)[Schema.bindings].orEmpty()
        if (path in recorded) return
        val all = recorded + path
        val paths = if (Schema.bindings.hasRoomFor(all)) all else recorded.filter { files.leadsTo(it, file) } + path
        metadata.write(file.path, Schema.bindings, paths)
    }
}
