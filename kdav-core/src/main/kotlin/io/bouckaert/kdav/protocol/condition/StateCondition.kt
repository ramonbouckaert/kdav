package io.bouckaert.kdav.protocol.condition

import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.SYNC_TOKEN_PREFIX

/** One condition in an `If` header. It has either a [stateToken] or an [entityTag]. */
internal class StateCondition(
    private val isNegated: Boolean,
    private val stateToken: String?,
    private val entityTag: String?,
) {
    /** Any other state token counts as one for a lock. */
    private val isForSync = stateToken?.startsWith(SYNC_TOKEN_PREFIX) == true

    val lockToken: String? get() = stateToken.takeUnless { isForSync }

    fun matches(resource: Resource?): Boolean {
        val hasState = when {
            stateToken == null -> resource?.etag == entityTag
            isForSync -> resource?.sync?.isCurrent(stateToken) == true // RFC 6578 section 5
            else -> resource?.locks.orEmpty().any { it.token == stateToken }
        }
        return hasState != isNegated
    }
}
