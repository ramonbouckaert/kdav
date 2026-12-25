package io.bouckaert.kdav.storage.engine.sync

/** The [differences] from what a client knew. After applying them, it knows the state that [token] stands for. */
internal class SyncDifferences(val differences: List<Difference>, val token: SyncToken, val isComplete: Boolean)
