package io.bouckaert.kdav.protocol.property.update

import io.ktor.http.HttpStatusCode

/** Why a property cannot be changed. The [description] is for people. */
internal data class Refusal(
    val status: HttpStatusCode,
    val condition: String? = null,
    val description: String? = null,
)
