package io.bouckaert.kdav

import io.ktor.http.HttpStatusCode
import org.w3c.dom.Element
import org.xml.sax.ErrorHandler
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import java.io.OutputStream
import javax.xml.namespace.QName
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.stream.XMLOutputFactory
import javax.xml.stream.XMLStreamWriter

internal const val DAV_NAMESPACE = "DAV:"
private const val XML_NAMESPACE = "http://www.w3.org/XML/1998/namespace"

internal fun dav(name: String) = QName(DAV_NAMESPACE, name)

private val externalEntity = Regex("""<!(DOCTYPE|ENTITY)\s[^>\[]*\s(SYSTEM|PUBLIC)\s""")

/** Refusing every DOCTYPE rules out both external entities and entity expansion attacks. */
private val documentBuilders = DocumentBuilderFactory.newInstance().apply {
    isNamespaceAware = true
    isXIncludeAware = false
    isExpandEntityReferences = false
    setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
}

private object ThrowingErrorHandler : ErrorHandler {
    override fun warning(e: SAXParseException) = Unit
    override fun error(e: SAXParseException) = throw e
    override fun fatalError(e: SAXParseException) = throw e
}

internal fun parseXml(body: ByteArray): Element = try {
    val builder = synchronized(documentBuilders) { documentBuilders.newDocumentBuilder() }
    builder.setErrorHandler(ThrowingErrorHandler)
    builder.parse(InputSource(body.inputStream())).documentElement
} catch (_: SAXException) {
    if (externalEntity.containsMatchIn(body.decodeToString())) {
        throw DavException(HttpStatusCode.Forbidden, "no-external-entities")
    }
    throw DavException(HttpStatusCode.BadRequest)
} catch (_: java.io.IOException) { // invalid character encoding
    throw DavException(HttpStatusCode.BadRequest)
}

internal val Element.qName: QName get() = QName(namespaceURI.orEmpty(), localName)

internal val Element.childElements: List<Element>
    get() = (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }

internal fun Element.child(name: QName): Element? = childElements.firstOrNull { it.qName == name }

/** Writes a document whose root is the `DAV:` element [root], with `D` bound to `DAV:`. */
internal inline fun writeXml(output: OutputStream, root: String, content: XMLStreamWriter.() -> Unit) {
    val writer = XMLOutputFactory.newInstance().createXMLStreamWriter(output, "UTF-8")
    writer.writeStartDocument("UTF-8", "1.0")
    writer.writeStartElement("D", root, DAV_NAMESPACE)
    writer.writeNamespace("D", DAV_NAMESPACE)
    writer.content()
    writer.writeEndElement()
    writer.writeEndDocument()
    writer.flush()
}

internal inline fun XMLStreamWriter.element(name: QName, content: XMLStreamWriter.() -> Unit = {}) {
    when (name.namespaceURI) {
        DAV_NAMESPACE -> writeStartElement("D", name.localPart, DAV_NAMESPACE)
        XML_NAMESPACE -> writeStartElement("xml", name.localPart, XML_NAMESPACE)
        "" -> writeStartElement(name.localPart)
        else -> {
            writeStartElement("x", name.localPart, name.namespaceURI)
            writeNamespace("x", name.namespaceURI)
        }
    }
    content()
    writeEndElement()
}

internal fun XMLStreamWriter.element(name: QName, text: String) = element(name) { writeCharacters(text) }

internal fun XMLStreamWriter.status(status: HttpStatusCode) =
    element(dav("status"), "HTTP/1.1 ${status.value} ${status.description}")
