package io.bouckaert.kdav.storage

import java.io.InputStream

/**
 * The content of a non-collection, consistent with [resource]. The caller closes [stream]. If the content is replaced
 * through the store before all of it has been read, reading the rest fails.
 */
public class Content(public val resource: Resource, public val stream: InputStream)
