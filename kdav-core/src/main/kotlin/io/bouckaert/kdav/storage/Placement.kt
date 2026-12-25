package io.bouckaert.kdav.storage

/** Asks for the member called [name] to be moved to [position]. */
public data class Placement(public val name: String, public val position: Position)
