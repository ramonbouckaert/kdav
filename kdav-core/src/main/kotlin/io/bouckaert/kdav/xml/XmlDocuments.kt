package io.bouckaert.kdav.xml

import org.w3c.dom.Element
import org.xml.sax.ErrorHandler
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import java.io.IOException
import javax.xml.XMLConstants.XMLNS_ATTRIBUTE_NS_URI
import javax.xml.namespace.QName
import javax.xml.parsers.DocumentBuilder
import javax.xml.parsers.DocumentBuilderFactory

private val documentBuilders = DocumentBuilderFactory.newInstance().apply {
    isNamespaceAware = true
    isXIncludeAware = false
    isExpandEntityReferences = false
    // Refusing every DOCTYPE rules out both external entities and entity expansion attacks.
    setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    // Elements are processed recursively, so unlimited nesting could exhaust the stack.
    setAttribute("jdk.xml.maxElementDepth", "200")
    // No limit. [Detacher] adds attributes, so with one, a property could be accepted but not read back.
    setAttribute("jdk.xml.elementAttributeLimit", "0")
}

private object ThrowingErrorHandler : ErrorHandler {
    override fun warning(e: SAXParseException) = Unit
    override fun error(e: SAXParseException) = throw e
    override fun fatalError(e: SAXParseException) = throw e
}

private fun documentBuilder(): DocumentBuilder =
    synchronized(documentBuilders) { documentBuilders.newDocumentBuilder() }.apply {
        setErrorHandler(ThrowingErrorHandler)
    }

/** Parses XML from any source, throwing [SAXException] or [IOException] if it is not well-formed. */
internal fun parseDocument(xml: ByteArray): Element {
    val document = documentBuilder().parse(InputSource(xml.inputStream()))
    // WebDAV uses XML 1.0. Version 1.1 allows characters that 1.0 cannot represent.
    if (document.xmlVersion != "1.0") throw SAXException("XML ${document.xmlVersion} is not supported")
    return document.documentElement
}

/** A new `DAV:` element containing only text. */
internal fun davElement(name: QName, text: String): Element =
    documentBuilder().newDocument().createElementNS(DAV_NAMESPACE, "D:${name.localPart}").apply {
        setAttributeNS(XMLNS_ATTRIBUTE_NS_URI, "xmlns:D", DAV_NAMESPACE)
        textContent = text
    }
