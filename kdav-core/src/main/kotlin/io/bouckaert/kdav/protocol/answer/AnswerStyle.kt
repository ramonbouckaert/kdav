package io.bouckaert.kdav.protocol.answer

/** How to answer a request for the properties of resources. */
internal class AnswerStyle(
    /** The start of the absolute URL of anything on this server. */
    val server: String,
    /** Whether redirect references are to be reported themselves, and not where they lead. */
    val showsReferences: Boolean,
    /** Whether to leave out properties that a resource does not have. */
    val omitsMissing: Boolean,
)
