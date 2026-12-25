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

    /** The names of [attributes] are written as they are, so any prefix has to be declared, unless it is `xml`. */
    fun element(name: QName, attributes: Map<String, String> = emptyMap()) = raw("<${startTag(name, attributes)}/>")

    fun element(name: QName, text: String, attributes: Map<String, String> = emptyMap()) =
        element(name, attributes) { text(text) }

    inline fun element(name: QName, attributes: Map<String, String> = emptyMap(), content: XmlWriter.() -> Unit) {
        val tag = startTag(name, attributes)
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
        for (attribute in element.attributeList) attribute(attribute.name, attribute.value)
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

    /** What is in the tag for [name]: also a declaration if its namespace needs one, and the [attributes]. */
    fun startTag(name: QName, attributes: Map<String, String>): String = buildString {
        val writer = XmlWriter(this)
        when (name.namespaceURI) {
            DAV_NAMESPACE -> append("D:${name.localPart}")
            XML_NS_URI -> append("xml:${name.localPart}")
            "" -> append(name.localPart)
            else -> {
                append("x:${name.localPart}")
                writer.attribute("xmlns:x", name.namespaceURI)
            }
        }
        for ((attribute, value) in attributes) writer.attribute(attribute, value)
    }

    private fun attribute(name: String, value: String) {
        raw(" $name=\"")
        escape(value, isAttribute = true)
        raw("\"")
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
