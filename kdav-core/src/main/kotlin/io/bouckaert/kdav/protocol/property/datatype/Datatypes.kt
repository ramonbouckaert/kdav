package io.bouckaert.kdav.protocol.property.datatype

import io.bouckaert.kdav.xml.CONTENT_LANGUAGE
import io.bouckaert.kdav.xml.XmlWriter
import io.bouckaert.kdav.xml.attributeList
import io.bouckaert.kdav.xml.dav
import io.bouckaert.kdav.xml.qName
import org.w3c.dom.Element
import org.xml.sax.SAXException
import java.io.StringReader
import javax.xml.XMLConstants.ACCESS_EXTERNAL_DTD
import javax.xml.XMLConstants.ACCESS_EXTERNAL_SCHEMA
import javax.xml.XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI
import javax.xml.XMLConstants.W3C_XML_SCHEMA_NS_URI
import javax.xml.XMLConstants.XMLNS_ATTRIBUTE_NS_URI
import javax.xml.namespace.QName
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamSource
import javax.xml.validation.SchemaFactory

/**
 * The types that XML Schema defines, except for those whose values mean something only within a whole document:
 * `ID`, `IDREF`, `ENTITY` and `NOTATION`.
 */
private val datatypes = """
    string boolean decimal float double duration dateTime time date gYearMonth gYear gMonthDay gDay gMonth hexBinary
    base64Binary anyURI QName normalizedString token language NMTOKEN NMTOKENS Name NCName integer nonPositiveInteger
    negativeInteger long int short byte nonNegativeInteger unsignedLong unsignedInt unsignedShort unsignedByte
    positiveInteger
""".trim().split(Regex("\\s+")).toSet()

/**
 * As much as a resource's properties can have in total. Checking a longer value could take very long, because the time
 * can grow with the square of the length.
 */
private const val MAX_TYPED_LENGTH = 32 * 1024

/** The properties that RFC 2518 defines and clients can set. The types of these are known. */
private val webDavProperties = setOf(dav("displayname"), CONTENT_LANGUAGE, dav("source"))

/** Without any types of its own, this can still check a value against one that XML Schema defines. */
private val schema by lazy {
    val factory = SchemaFactory.newInstance(W3C_XML_SCHEMA_NS_URI).apply {
        setProperty(ACCESS_EXTERNAL_DTD, "")
        setProperty(ACCESS_EXTERNAL_SCHEMA, "")
    }
    factory.newSchema(StreamSource(StringReader("<xs:schema xmlns:xs='$W3C_XML_SCHEMA_NS_URI'/>")))
}

/**
 * The XML Schema type that a client says this property has (RFC 4316 section 4). Null if it does not say, or if kdav
 * does not know the type or cannot check the value.
 */
internal val Element.datatype: String?
    get() {
        val type = getAttributeNS(W3C_XML_SCHEMA_INSTANCE_NS_URI, "type").trim()
        val name = type.substringAfter(':')
        val prefix = type.substringBefore(':', missingDelimiterValue = "").ifEmpty { null }
        return name.takeIf {
            it in datatypes && lookupNamespaceURI(prefix) == W3C_XML_SCHEMA_NS_URI &&
                textContent.length <= MAX_TYPED_LENGTH
        }
    }

/** Whether the value of this property has its [datatype], which must not be null. */
internal fun Element.fitsDatatype(): Boolean {
    val value = cloneNode(true) as Element
    // The type allows no other attributes, but a property can have some, like xml:lang.
    val type = value.getAttributeNodeNS(W3C_XML_SCHEMA_INSTANCE_NS_URI, "type")
    value.attributeList
        .filterNot { it.namespaceURI == XMLNS_ATTRIBUTE_NS_URI || it === type }
        .forEach { value.removeAttributeNode(it) }
    return try {
        schema.newValidator().validate(DOMSource(value))
        true
    } catch (_: SAXException) {
        false
    }
}

/** This property without its type, if RFC 4316 section 5 says that PROPFIND should leave it out. */
internal fun Element.withoutObviousDatatype(): Element {
    if (qName !in webDavProperties && datatype != "string") return this
    return (cloneNode(true) as Element).apply { removeAttributeNS(W3C_XML_SCHEMA_INSTANCE_NS_URI, "type") }
}

/** Writes an empty element for a property, with its [datatype] if that is not null. */
internal fun XmlWriter.typedElement(name: QName, datatype: String?) {
    if (datatype == null) return element(name)
    val attributes = mapOf(
        "xmlns:xsi" to W3C_XML_SCHEMA_INSTANCE_NS_URI,
        "xmlns:xs" to W3C_XML_SCHEMA_NS_URI,
        "xsi:type" to "xs:$datatype",
    )
    element(name, attributes)
}
