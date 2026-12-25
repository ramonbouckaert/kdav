package io.bouckaert.kdav.protocol.search

import io.bouckaert.kdav.protocol.property.DISPLAY_NAME
import io.bouckaert.kdav.protocol.property.LiveProperties
import io.bouckaert.kdav.xml.CONTENT_LANGUAGE
import io.bouckaert.kdav.xml.XmlWriter
import io.bouckaert.kdav.xml.dav
import javax.xml.XMLConstants.W3C_XML_SCHEMA_NS_URI
import javax.xml.namespace.QName

/** Describes what queries can have in them, which is the same everywhere (RFC 5323 section 5.19). */
internal class BasicSearchSchema(live: LiveProperties<*>) {
    /** The ones whose types are known, by type. Clients set the last two. */
    private val properties: Map<String, List<QName>> =
        (live.datatypes + listOf(DISPLAY_NAME, CONTENT_LANGUAGE).associateWith { "string" })
            .entries.groupBy({ it.value }, { it.key })

    fun writeTo(out: XmlWriter) = out.element(dav("basicsearchschema")) {
        element(dav("properties")) {
            for ((type, names) in properties) {
                describe(type) { element(dav("prop")) { names.forEach { element(it) } } }
            }
            describe(null) { element(dav("any-other-property")) }
        }
        element(dav("operators")) {
            // The operators themselves are not optional, but typed literals are.
            for (name in listOf("eq", "lt", "lte", "gt", "gte")) {
                operator(name, "operand-property", "operand-typed-literal")
            }
            operator("like", "operand-property", "operand-literal")
            operator("language-defined", "operand-property")
            operator("language-matches", "operand-property", "operand-literal")
        }
    }

    private fun XmlWriter.describe(datatype: String?, properties: XmlWriter.() -> Unit) = element(dav("propdesc")) {
        properties()
        if (datatype != null) element(dav("datatype")) { element(QName(W3C_XML_SCHEMA_NS_URI, datatype)) }
        for (use in listOf("searchable", "selectable", "sortable")) element(dav(use))
    }

    private fun XmlWriter.operator(name: String, vararg operands: String) =
        element(dav("opdesc")) { (listOf(name) + operands).forEach { element(dav(it)) } }
}
