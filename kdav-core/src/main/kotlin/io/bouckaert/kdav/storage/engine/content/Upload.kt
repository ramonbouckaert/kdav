package io.bouckaert.kdav.storage.engine.content

import io.bouckaert.kdav.storage.Position
import org.w3c.dom.Element
import java.time.Instant
import javax.xml.namespace.QName

/** An upload, the metadata to record with it, the lock tokens submitted with it, and where it goes. */
internal class Upload(
    val file: UploadFile,
    val contentType: String?,
    val properties: Map<QName, Element>,
    val lockTokens: Set<String>,
    val position: Position?,
    val modified: Instant?,
)
