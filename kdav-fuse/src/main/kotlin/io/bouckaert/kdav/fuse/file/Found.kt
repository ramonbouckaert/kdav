package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Attributes

/** What the server has said about a path. */
internal class Found(
    /** Null if there was nothing. */
    val attributes: Attributes?,
    /** When the answer came, or when we asked if it was a list. A list for which we ask after that is newer. */
    val time: Long,
)
