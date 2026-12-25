package io.bouckaert.kdav.protocol.redirect

import io.ktor.server.application.ApplicationCall

internal const val REDIRECT_REF = "Redirect-Ref"
internal const val APPLY_TO_REDIRECT_REF = "Apply-To-Redirect-Ref"

/** Whether the request is meant for redirect references themselves (RFC 4437 section 12.2). */
internal val ApplicationCall.appliesToReferences: Boolean
    get() = request.headers[APPLY_TO_REDIRECT_REF].equals("T", ignoreCase = true)
