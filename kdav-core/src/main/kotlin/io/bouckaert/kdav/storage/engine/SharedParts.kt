package io.bouckaert.kdav.storage.engine

import io.bouckaert.kdav.storage.engine.hidden.PlaceRegister
import io.bouckaert.kdav.storage.engine.operation.Coordinator
import io.bouckaert.kdav.storage.engine.operation.OpenFiles
import io.bouckaert.kdav.storage.metadata.snapshot.SnapshotStore
import kotlinx.coroutines.CoroutineDispatcher
import java.nio.file.Path
import java.time.InstantSource

/** What a store has only once, whoever uses it. */
internal class SharedParts(
    /** The directory that everything is in, by its real path. */
    val root: Path,
    val snapshots: SnapshotStore,
    val dispatcher: CoroutineDispatcher,
    val clock: InstantSource,
) {
    val mutexes: Coordinator.Mutexes = Coordinator.Mutexes()
    val places: PlaceRegister = PlaceRegister(clock)
    val openFiles: OpenFiles = OpenFiles()
}
