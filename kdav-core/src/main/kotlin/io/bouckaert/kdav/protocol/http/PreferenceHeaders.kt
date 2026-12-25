package io.bouckaert.kdav.protocol.http

import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header

internal const val PREFER = "Prefer"
internal const val MINIMAL = "return=minimal"
internal const val REPRESENTATION = "return=representation"
internal const val DEPTH_NOROOT = "depth-noroot"

internal val ApplicationCall.preferences: Preferences
    get() = Preferences(request.headers.getAll(PREFER).orEmpty().joinToString(","))

/** Tells the client which of its preferences were followed. */
internal fun ApplicationCall.preferencesApplied(vararg applied: String?) {
    val value = applied.filterNotNull().joinToString()
    if (value.isNotEmpty()) response.header("Preference-Applied", value)
}
