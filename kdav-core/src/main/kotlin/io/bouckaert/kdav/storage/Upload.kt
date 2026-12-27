package io.bouckaert.kdav.storage

import org.w3c.dom.Element
import java.nio.channels.WritableByteChannel
import java.time.Instant
import javax.xml.namespace.QName

/**
 * Content that a client sends, and what it says about it.
 *
 * @property contentType the media type. If it is null, what is recorded for the resource stays as it is.
 * @property properties are added to those that the resource already has.
 * @property modified becomes the modification time, to the second, unless the user may not set it.
 * @property offset where the content goes in a file that keeps the rest of what is in it. If it is null, the content is
 * all that the file has afterwards.
 * @property write writes the content. If it fails, nothing changes.
 */
public class Upload(
    public val contentType: String? = null,
    public val properties: Map<QName, Element> = emptyMap(),
    public val modified: Instant? = null,
    public val offset: Offset? = null,
    public val write: suspend (WritableByteChannel) -> Unit,
)
