package io.bouckaert.kdav.storage.engine.hidden

import io.bouckaert.kdav.storage.Housekeeping
import io.bouckaert.kdav.storage.engine.operation.Session
import io.bouckaert.kdav.storage.metadata.snapshot.SnapshotStore
import java.nio.file.Path

/** Deletes old snapshots and leftovers from [root]. */
internal class Housekeeper(
    private val root: Path,
    private val session: Session,
    private val snapshots: SnapshotStore,
    private val leftovers: Leftovers,
) : Housekeeping {
    override suspend fun removeExpired() {
        try {
            session.io { snapshots.destroyExpired(root) }
        } finally {
            leftovers.delete()
        }
    }
}
