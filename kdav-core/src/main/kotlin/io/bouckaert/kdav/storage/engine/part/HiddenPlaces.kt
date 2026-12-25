package io.bouckaert.kdav.storage.engine.part

import java.nio.file.Path

/** Gives out places that no client can see, for things that are not finished yet or on their way out. */
internal interface HiddenPlaces {
    /** A new place in [directory]. */
    fun within(directory: Path): HiddenPlace

    /** A new place next to [target], where something inherits the right default ACL and can be linked. */
    fun nextTo(target: Path): HiddenPlace = within(target.parent)
}
