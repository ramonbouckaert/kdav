package io.bouckaert.kdav.storage.engine.version

import io.bouckaert.kdav.storage.metadata.snapshot.VersionId

internal class SavedVersion(val id: VersionId, val state: SavedState, val predecessor: SavedVersion?)
