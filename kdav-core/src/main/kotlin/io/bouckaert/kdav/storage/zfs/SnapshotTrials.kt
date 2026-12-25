package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.storage.filesystem.Dataset
import org.slf4j.LoggerFactory
import java.time.Duration

/** Finds out whether this process can use snapshots of a dataset, because no command says what a user may do. */
internal class SnapshotTrials(
    /** Tries it, and returns what the problem is, or null if there is none. */
    private val attempt: (Dataset) -> String?,
) {
    private class Trial(val succeeded: Boolean, val time: Long)

    /** By the name of the dataset. */
    private val trials = HashMap<String, Trial>()

    /** Finds out once. Failures are tried again after a while. */
    fun isUsable(dataset: Dataset): Boolean = synchronized(trials) {
        val previous = trials[dataset.name]
        if (previous != null && (previous.succeeded || System.nanoTime() - previous.time < RETRY_AFTER.toNanos())) {
            return previous.succeeded
        }
        val problem = attempt(dataset)
        if (problem != null && previous == null) logger.warn("No sync or versions on {}: {}", dataset.name, problem)
        trials[dataset.name] = Trial(problem == null, System.nanoTime())
        return problem == null
    }

    private companion object {
        val RETRY_AFTER: Duration = Duration.ofMinutes(1)
        val logger = LoggerFactory.getLogger(SnapshotTrials::class.java)!!
    }
}
