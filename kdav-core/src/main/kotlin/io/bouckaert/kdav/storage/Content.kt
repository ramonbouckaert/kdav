package io.bouckaert.kdav.storage

import java.io.InputStream

/**
 * The content of a non-collection, consistent with [resource]. The caller closes [stream]. If the content is replaced
 * through the store before all of it has been read, reading the rest fails. If another program changes it, that fails
 * too, unless the file still has what was read last. So others can add to a file while it is read, like to a log.
 */
public class Content(public val resource: Resource, public val stream: InputStream)
