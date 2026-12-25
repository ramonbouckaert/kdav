package io.bouckaert.kdav.storage.metadata.record

/** The order recorded for a collection: the URI of its [type], and the members that have a place in it. */
internal class RecordedOrder(
    val type: String,
    /** These can include members that have gone since. */
    val names: List<String>,
)
