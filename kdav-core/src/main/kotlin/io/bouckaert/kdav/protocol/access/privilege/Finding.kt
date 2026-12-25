package io.bouckaert.kdav.protocol.access.privilege

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.protocol.url.Urls
import io.bouckaert.kdav.protocol.url.VersionPath
import io.bouckaert.kdav.protocol.url.version
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason

/** Finds a resource or a version, or says which collection on the way there the user may not look in. */
internal suspend fun ResourceStore.find(path: ResourcePath, urls: Urls): Resource? = try {
    VersionPath.parse(path)?.let { version(it)?.resource } ?: find(path)
} catch (e: StoreException) {
    if (e.reason != Reason.NotPermitted) throw e
    val found = generateSequence(path) { if (it.isRoot) null else it.parent }.drop(1).toList()
        .firstOrNull { isFound(it) } ?: throw e
    throw MissingPrivilegesException(urls.href(found, isCollection = true), Privilege.Read)
}

private suspend fun ResourceStore.isFound(path: ResourcePath): Boolean = try {
    find(path) != null
} catch (_: StoreException) {
    false
}
