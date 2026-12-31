package io.bouckaert.kdav.fuse.client

import java.io.IOException
import java.io.InputStream
import javax.xml.namespace.QName
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants
import javax.xml.stream.XMLStreamException
import javax.xml.stream.XMLStreamReader

/** Says whether a file can be executed. It comes from Apache. */
internal val EXECUTABLE = QName("http://apache.org/dav/props/", "executable")

/** When a file was modified, exactly. Only kdav has this, and `getlastmodified` has only seconds. */
internal val MODIFIED = kdav("modified")

/** In a request, the folders above another one. */
internal val ANCESTORS = kdav("ancestors")

/** In a request, which lists are wanted too, and in the answer all of them, which are each a [LIST]. */
internal val LISTS = kdav("lists")
private val LIST = kdav("list")

private fun kdav(name: String) = QName("tag:bouckaert.io,2026:kdav", name)

/**
 * Reads the answer to a PROPFIND (RFC 4918 section 14.16) while it arrives, and calls [found] with each URL in it and
 * its properties. A folder can have any number of files, so this never has all of the answer in memory.
 */
internal fun readProperties(answer: InputStream, found: (href: String, properties: Properties) -> Unit) =
    readResponses(answer) { readResponse(found) }

/**
 * Like [readProperties], for an answer that can have more lists. Calls [end] where they start, and then [list] with
 * each of them, as soon as that is complete.
 */
internal fun readLists(
    answer: InputStream,
    found: (href: String, properties: Properties) -> Unit,
    end: () -> Unit,
    list: (List<Pair<String, Properties>>) -> Unit,
) {
    val readMore: XMLStreamReader.() -> Unit = {
        if (name == LISTS) {
            end()
            forEachChild { if (name == LIST) list(readList()) else skip() }
        } else {
            skip()
        }
    }
    readResponses(answer, readMore) { readResponse(found) }
}

private fun XMLStreamReader.readList() = buildList {
    forEachChild { if (davName == "response") readResponse { href, properties -> add(href to properties) } else skip() }
}

/** Every status in the [answer] to a request that can succeed or fail in parts. One that makes no sense is 0. */
internal fun readStatuses(answer: InputStream): List<Int> = buildList {
    readResponses(answer) {
        forEachChild {
            when (davName) {
                "status" -> add(readStatus())
                "propstat" -> forEachChild { if (davName == "status") add(readStatus()) else skip() }
                else -> skip()
            }
        }
    }
}

/** Calls [read] for each `response` in the `multistatus` that the [answer] has to be, and [other] for what else is. */
private fun readResponses(
    answer: InputStream,
    other: XMLStreamReader.() -> Unit = { skip() },
    read: XMLStreamReader.() -> Unit,
) = try {
    val reader = xmlInput.createXMLStreamReader(answer)
    while (reader.next() != XMLStreamConstants.START_ELEMENT) continue
    if (reader.davName != "multistatus") throw IOException("The answer of the server is not one of WebDAV")
    reader.forEachChild { if (reader.davName == "response") reader.read() else reader.other() }
    // It is only valid if there is nothing after this. That also makes sure that the connection can be used again.
    while (reader.hasNext()) reader.next()
} catch (e: XMLStreamException) {
    throw e.nestedException as? IOException ?: IOException("The answer of the server is not valid", e)
}

private val xmlInput = XMLInputFactory.newFactory().apply {
    // Nothing that is needed has these, and they can make a small answer take any amount of memory.
    setProperty(XMLInputFactory.SUPPORT_DTD, false)
    setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
}

private fun XMLStreamReader.readResponse(found: (href: String, properties: Properties) -> Unit) {
    var href: String? = null
    var properties: Properties? = null
    forEachChild {
        when (davName) {
            "href" -> href = text()
            "propstat" -> readPropstat()?.let { properties = it }
            // This is there instead if something is wrong with the resource, or if it has none of the properties.
            "status" -> if (readStatus() in Status.SUCCESS) properties = Properties()
            else -> skip()
        }
    }
    found(href ?: return, properties ?: return)
}

/** Some properties, or null if the server says that it does not have them, or that they are secret. */
private fun XMLStreamReader.readPropstat(): Properties? {
    val properties = Properties()
    var isFound = false
    forEachChild {
        when (davName) {
            "prop" -> readProp(properties)
            "status" -> isFound = readStatus() in Status.SUCCESS
            else -> skip()
        }
    }
    return properties.takeIf { isFound }
}

private fun XMLStreamReader.readProp(properties: Properties) = forEachChild {
    when (davName) {
        "resourcetype" -> forEachChild {
            if (davName == "collection") properties.isFolder = true
            skip()
        }
        "reftarget" -> forEachChild { if (davName == "href") properties.target = text() else skip() }
        "getcontentlength" -> properties.size = text().toLongOrNull()
        "getlastmodified" -> properties.lastModified = text()
        "getetag" -> properties.etag = text()
        "quota-available-bytes" -> properties.available = text().toLongOrNull()
        "quota-used-bytes" -> properties.used = text().toLongOrNull()
        else -> when (name) {
            EXECUTABLE -> properties.isExecutable = text() == "T"
            MODIFIED -> properties.exactlyModified = parseExactDate(text())
            else -> skip()
        }
    }
}

/** The name of the current element, or null if it is not one of WebDAV: others can have the same names. */
private val XMLStreamReader.davName: String? get() = localName.takeIf { namespaceURI == "DAV:" }

/** Calls [read] for each element in the current one. That has to read all of it, or [skip] it. */
private inline fun XMLStreamReader.forEachChild(read: () -> Unit) {
    while (next() != XMLStreamConstants.END_ELEMENT) if (eventType == XMLStreamConstants.START_ELEMENT) read()
}

/** Goes to the end of the current element. Whatever is in one that is not known does not count. */
private fun XMLStreamReader.skip() {
    var depth = 1
    while (depth > 0) {
        when (next()) {
            XMLStreamConstants.START_ELEMENT -> depth++
            XMLStreamConstants.END_ELEMENT -> depth--
        }
    }
}

private fun XMLStreamReader.text(): String = buildString {
    while (next() != XMLStreamConstants.END_ELEMENT) {
        when (eventType) {
            XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> append(textCharacters, textStart, textLength)
            XMLStreamConstants.START_ELEMENT -> skip()
            // Without it, this would be another text.
            XMLStreamConstants.ENTITY_REFERENCE -> throw XMLStreamException("The entity $localName is not known")
        }
    }
}.trim()

/** The number in something like `HTTP/1.1 200 OK`. */
private fun XMLStreamReader.readStatus(): Int = text().split(' ').getOrNull(1)?.toIntOrNull() ?: 0
