package io.bouckaert.kdav.protocol.method

import io.bouckaert.kdav.protocol.http.ACL
import io.bouckaert.kdav.protocol.http.BIND
import io.bouckaert.kdav.protocol.http.COPY
import io.bouckaert.kdav.protocol.http.LOCK
import io.bouckaert.kdav.protocol.http.MKCOL
import io.bouckaert.kdav.protocol.http.MKREDIRECTREF
import io.bouckaert.kdav.protocol.http.MOVE
import io.bouckaert.kdav.protocol.http.ORDERPATCH
import io.bouckaert.kdav.protocol.http.PROPFIND
import io.bouckaert.kdav.protocol.http.PROPPATCH
import io.bouckaert.kdav.protocol.http.REBIND
import io.bouckaert.kdav.protocol.http.REPORT
import io.bouckaert.kdav.protocol.http.SEARCH
import io.bouckaert.kdav.protocol.http.UNBIND
import io.bouckaert.kdav.protocol.http.UNLOCK
import io.bouckaert.kdav.protocol.http.UPDATEREDIRECTREF
import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.protocol.resource.LocatedResource
import io.bouckaert.kdav.storage.Resource
import io.ktor.http.HttpMethod

/** The methods that work on each kind of resource, in the order that clients get them in. */
internal object SupportedMethods {
    private val common = listOf(
        HttpMethod.Options, HttpMethod.Delete, PROPFIND, PROPPATCH, COPY, MOVE, LOCK, UNLOCK, REPORT, ACL, SEARCH,
    )
    private val redirect = common + UPDATEREDIRECTREF
    private val collection =
        common + listOf(HttpMethod.Get, HttpMethod.Head, HttpMethod.Post, BIND, UNBIND, REBIND, ORDERPATCH)
    private val file = common + listOf(HttpMethod.Get, HttpMethod.Head, HttpMethod.Put, HttpMethod.Patch)

    /** For a URL that has nothing. */
    private val unmapped =
        listOf(HttpMethod.Options, HttpMethod.Put, HttpMethod.Patch, MKCOL, LOCK, MKREDIRECTREF)
    val principal = listOf(HttpMethod.Options, PROPFIND, REPORT)

    /** For the files of the page that shows a collection. */
    val pageFile = listOf(HttpMethod.Options, HttpMethod.Get, HttpMethod.Head)

    /** Every method that works on anything. */
    val all: Set<HttpMethod> = listOf(redirect, collection, file, unmapped, principal, pageFile).flatten().toSet()

    /** The ones that work on this [resource], or on a URL that has nothing if that is null. */
    fun of(resource: Resource?): List<HttpMethod> = when {
        resource == null -> unmapped
        resource.redirect != null -> redirect
        resource.isCollection -> collection
        else -> file
    }

    fun of(resource: Described): List<HttpMethod> =
        if (resource is LocatedResource) of(resource.resource) else principal
}
