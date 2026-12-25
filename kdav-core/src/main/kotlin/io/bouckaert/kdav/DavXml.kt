package io.bouckaert.kdav

import io.ktor.http.HttpStatusCode
import org.w3c.dom.Attr
import org.w3c.dom.Element
import org.w3c.dom.Text
import org.xml.sax.ErrorHandler
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import java.io.IOException
import javax.xml.XMLConstants.XMLNS_ATTRIBUTE_NS_URI
import javax.xml.XMLConstants.XML_NS_URI
import javax.xml.namespace.QName
import javax.xml.parsers.DocumentBuilder
import javax.xml.parsers.DocumentBuilderFactory

internal const val DAV_NAMESPACE = "DAV:"

internal fun dav(name: String) = QName(DAV_NAMESPACE, name)

private val externalEntity = Regex("""<!(DOCTYPE|ENTITY)\s[^>\[]*\s(SYSTEM|PUBLIC)\s""")

private val documentBuilders = DocumentBuilderFactory.newInstance().apply {
    isNamespaceAware = true
    isXIncludeAware = false
    isExpandEntityReferences = false
    // Refusing every DOCTYPE rules out both external entities and entity expansion attacks.
    setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    // Elements are processed recursively, so unlimited nesting could exhaust the stack.
    setAttribute("jdk.xml.maxElementDepth", "200")
    // No limit. [detached] adds attributes, so with one, a property could be accepted but not read back.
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

/** Parses a request body. */
internal fun parseXml(body: ByteArray): Element = try {
    parseDocument(body)
} catch (_: SAXException) {
    if (externalEntity.containsMatchIn(body.decodeToString())) {
        throw DavException(HttpStatusCode.Forbidden, "no-external-entities")
    }
    throw DavException(HttpStatusCode.BadRequest)
} catch (_: IOException) { // invalid character encoding
    throw DavException(HttpStatusCode.BadRequest)
}

internal val Element.qName: QName get() = QName(namespaceURI.orEmpty(), localName)

internal val Element.childElements: List<Element>
    get() = (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }

internal fun Element.child(name: QName): Element? = childElements.firstOrNull { it.qName == name }

internal val Element.attributeList: List<Attr>
    get() = (0 until attributes.length).map { attributes.item(it) as Attr }

/** A new `DAV:` element containing only text. */
internal fun davElement(name: QName, text: String): Element =
    documentBuilder().newDocument().createElementNS(DAV_NAMESPACE, "D:${name.localPart}").apply {
        setAttributeNS(XMLNS_ATTRIBUTE_NS_URI, "xmlns:D", DAV_NAMESPACE)
        textContent = text
    }

/** A copy that means the same outside its document: it declares every namespace and `xml:lang` in scope. */
internal fun Element.detached(): Element = Detacher().detach(this)

/**
 * Makes [detached] copies of the elements in one request. It refuses to add more to them than a request can hold,
 * because each copy gets every declaration: a small request with many of both could otherwise use up all memory.
 */
internal class Detacher {
    private var room = MAX_XML_BODY

    fun detach(element: Element): Element {
        val copy = element.cloneNode(true) as Element
        generateSequence(element.parentNode as? Element) { it.parentNode as? Element }
            .flatMap { it.attributeList }
            .filter { it.namespaceURI == XMLNS_ATTRIBUTE_NS_URI || it.name == "xml:lang" }
            // The nearest ancestor wins. Looking these up by namespace would be slow if there are many.
            .filterNot { copy.hasAttribute(it.name) }
            .forEach {
                room -= it.name.length + it.value.length
                if (room < 0) throw DavException(HttpStatusCode.InsufficientStorage)
                copy.setAttributeNode(it.cloneNode(true) as Attr)
            }
        return copy
    }
}

/**
 * Writes XML so that parsing it again gives back the same text and attribute values. That includes
 * carriage returns, and line breaks in attributes, which a parser changes unless they are escaped.
 */
internal class XmlWriter(private val out: Appendable) {
    /** Writes a document whose root is the `DAV:` element [root], with the prefix `D` bound to `DAV:`. */
    inline fun document(root: String, content: XmlWriter.() -> Unit) {
        raw("""<?xml version="1.0" encoding="UTF-8"?><D:$root xmlns:D="$DAV_NAMESPACE">""")
        content()
        raw("</D:$root>")
    }

    fun element(name: QName) = raw("<${startTag(name)}/>")

    fun element(name: QName, text: String) = element(name) { text(text) }

    inline fun element(name: QName, content: XmlWriter.() -> Unit) {
        val tag = startTag(name)
        raw("<$tag>")
        content()
        raw("</${tag.substringBefore(' ')}>")
    }

    fun text(value: String) = escape(value, isAttribute = false)

    /**
     * Writes [element] with its original prefixes, leaving out comments and processing instructions. Where
     * [replacement] gives XML for something in it, that is written instead.
     */
    fun copy(element: Element, replacement: (Element) -> String? = { null }) {
        raw("<${element.tagName}")
        for (attribute in element.attributeList) {
            raw(" ${attribute.name}=\"")
            escape(attribute.value, isAttribute = true)
            raw("\"")
        }
        raw(">")
        for (i in 0 until element.childNodes.length) {
            when (val child = element.childNodes.item(i)) {
                is Element -> replacement(child)?.let { raw(it) } ?: copy(child, replacement)
                is Text -> text(child.data)
            }
        }
        raw("</${element.tagName}>")
    }

    fun raw(xml: String) {
        out.append(xml)
    }

    /** The tag for [name], followed by a declaration if its namespace needs one. */
    fun startTag(name: QName): String = when (name.namespaceURI) {
        DAV_NAMESPACE -> "D:${name.localPart}"
        XML_NS_URI -> "xml:${name.localPart}"
        "" -> name.localPart
        else -> {
            val namespace = StringBuilder().also { XmlWriter(it).escape(name.namespaceURI, isAttribute = true) }
            "x:${name.localPart} xmlns:x=\"$namespace\""
        }
    }

    private fun escape(value: String, isAttribute: Boolean) {
        for (char in value) {
            when (char) {
                '&' -> out.append("&amp;")
                '<' -> out.append("&lt;")
                '>' -> out.append("&gt;")
                '\r' -> out.append("&#13;")
                '\n', '\t', '"' -> if (isAttribute) out.append("&#${char.code};") else out.append(char)
                // Other control characters cannot appear in XML at all.
                in ' '..'\uFFFD' -> out.append(char)
            }
        }
    }
}

internal fun XmlWriter.status(status: HttpStatusCode) =
    element(dav("status"), "HTTP/1.1 ${status.value} ${status.description}")

internal inline fun XmlWriter.response(href: String, content: XmlWriter.() -> Unit) = element(dav("response")) {
    element(dav("href"), href)
    content()
}

internal inline fun XmlWriter.propstat(
    status: HttpStatusCode,
    condition: String? = null,
    description: String? = null,
    properties: XmlWriter.() -> Unit,
) = element(dav("propstat")) {
    element(dav("prop")) { properties() }
    status(status)
    if (condition != null) element(dav("error")) { element(dav(condition)) }
    if (description != null) element(dav("responsedescription"), description)
}
