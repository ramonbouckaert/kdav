package io.bouckaert.kdav.xml

import org.w3c.dom.Element
import org.w3c.dom.Text
import javax.xml.XMLConstants.XML_NS_URI
import javax.xml.namespace.QName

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
