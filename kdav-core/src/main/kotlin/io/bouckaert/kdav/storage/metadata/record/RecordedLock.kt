package io.bouckaert.kdav.storage.metadata.record

import io.bouckaert.kdav.storage.Lock
import io.bouckaert.kdav.storage.ResourcePath
import org.w3c.dom.Element
import java.time.Instant

/** What is recorded about a [Lock], which has the same properties. It may have expired. */
internal data class RecordedLock(
    val token: String,
    val root: ResourcePath,
    val isExclusive: Boolean,
    val isInfinite: Boolean,
    val owner: Element?,
    val creator: String?,
    val expires: Instant,
)
