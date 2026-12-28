package io.bouckaert.kdav.protocol.property.update

import io.bouckaert.kdav.protocol.property.MODIFIED
import io.bouckaert.kdav.protocol.property.file.EXECUTABLE
import io.bouckaert.kdav.protocol.property.file.GivenTime
import io.bouckaert.kdav.protocol.property.file.LAST_MODIFIED
import io.bouckaert.kdav.protocol.property.file.WINDOWS_LAST_MODIFIED
import io.bouckaert.kdav.protocol.property.file.parseExactTime
import io.bouckaert.kdav.protocol.property.file.parseFileDate
import io.bouckaert.kdav.protocol.property.file.parseUnixTime
import io.bouckaert.kdav.protocol.property.file.propertiesOfFile
import io.bouckaert.kdav.protocol.response.condition
import io.bouckaert.kdav.protocol.response.status
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.StoreException
import javax.xml.namespace.QName
import org.w3c.dom.Element

/** These properties after [changes] are made in order. */
internal fun Map<QName, Element>.after(changes: List<PropertyChange>): Map<QName, Element> {
    val result = LinkedHashMap(this)
    for (change in changes) {
        if (change.value == null || change.name in propertiesOfFile) result.remove(change.name)
        else result[change.name] = change.value
    }
    return result
}

/**
 * Whether the user may change what Linux itself keeps about this file, such as its modification time. Linux allows that
 * to the same people as changing its permissions: only the owner and root.
 */
internal val Resource.canChangeFile: Boolean get() = !isCollection && canChangePermissions

/** The time that this gives to a file, or null if it does not set one or the value is invalid. */
internal val PropertyChange.fileTime: GivenTime?
    get() = when (name) {
        LAST_MODIFIED -> value?.textContent?.let { parseUnixTime(it) ?: parseFileDate(it) }
        MODIFIED -> value?.textContent?.let(::parseExactTime)
        WINDOWS_LAST_MODIFIED -> value?.textContent?.let(::parseFileDate)
        else -> null
    }

/** The time that these changes give to a file, or null if they do not change it. */
internal val List<PropertyChange>.fileTime: GivenTime? get() = mapNotNull { it.fileTime }.lastOrNull()

/** What this makes of a file, or null if it sets something else or the value is invalid. */
internal val PropertyChange.isExecutable: Boolean?
    get() = if (name != EXECUTABLE) null else when (value?.textContent?.trim()) {
        "T" -> true
        "F" -> false
        else -> null
    }

/** What these changes make of a file, or null if it stays as it is. */
internal val List<PropertyChange>.isExecutable: Boolean? get() = mapNotNull { it.isExecutable }.lastOrNull()

/** Says of all these changes that the store has refused them, because of this [failure]. */
internal fun List<PropertyChange>.refusedFor(failure: StoreException): Map<QName, Refusal> =
    associate { it.name to Refusal(failure.reason.status, failure.condition) }
