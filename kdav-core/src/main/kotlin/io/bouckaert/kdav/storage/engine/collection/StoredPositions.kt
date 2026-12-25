package io.bouckaert.kdav.storage.engine.collection

import io.bouckaert.kdav.storage.Position

/** The same position with the name in it as [storedName] gives it. */
internal fun Position.with(storedName: (String) -> String): Position = when (this) {
    Position.First, Position.Last -> this
    is Position.Before -> Position.Before(storedName(name))
    is Position.After -> Position.After(storedName(name))
}
