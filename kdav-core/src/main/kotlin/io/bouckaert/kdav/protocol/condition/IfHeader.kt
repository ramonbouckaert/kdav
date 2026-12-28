package io.bouckaert.kdav.protocol.condition

import io.bouckaert.kdav.protocol.compression.ENTITY_TAG
import io.bouckaert.kdav.protocol.compression.withAnyCoding
import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.SYNC_TOKEN_PREFIX

/** The `If` header of a request, which is true if any of its [lists] is. */
internal class IfHeader private constructor(private val lists: List<StateList>) {
    /** Every lock token in the header counts as submitted, whether or not its condition is true. */
    val lockTokens: Set<String> = lists.flatMap { it.conditions }.mapNotNull { it.lockToken }.toSet()

    /** Evaluates the header, given the current state of the resource at the request's URL. This can use the disk. */
    fun matches(requested: Resource?): Boolean = lists.any { it.matches(requested) }

    /** Conditions in an `If` header that must all hold for one resource. */
    private class StateList(private val subject: Subject, val conditions: List<StateCondition>) {
        /** Whether they do, if [requested] is what is at the request's URL. */
        fun matches(requested: Resource?): Boolean {
            val resource = when (subject) {
                Subject.RequestUri -> requested
                is Subject.Other -> subject.resource
            }
            return conditions.all { it.matches(resource) }
        }
    }

    /** One condition in an `If` header. It has either a [stateToken] or an [entityTag]. */
    private class StateCondition(
        private val isNegated: Boolean,
        private val stateToken: String?,
        private val entityTag: String?,
    ) {
        /** Any other state token counts as one for a lock. */
        private val isForSync = stateToken?.startsWith(SYNC_TOKEN_PREFIX) == true

        val lockToken: String? get() = stateToken.takeUnless { isForSync }

        fun matches(resource: Resource?): Boolean {
            val hasState = when {
                stateToken == null -> entityTag in resource?.etag?.withAnyCoding.orEmpty()
                isForSync -> resource?.sync?.isCurrent(stateToken) == true // RFC 6578 section 5
                else -> resource?.locks.orEmpty().any { it.token == stateToken }
            }
            return hasState != isNegated
        }
    }

    /** What a list in an `If` header applies to. A null resource is unmapped, or outside this WebDAV tree. */
    sealed interface Subject {
        data object RequestUri : Subject

        class Other(val resource: Resource?) : Subject
    }

    companion object {
        /** What RFC 4918 section 10.1 calls a Coded-URL, such as a lock token in a header. */
        const val CODED_URL = """<[^<>\s]+>"""

        // The grammar in RFC 4918 section 10.4.2. Possessive, because Java would otherwise need a deep stack for a long
        // header.
        private const val CONDITION = """((?i:Not)\s*)?(?:($CODED_URL)|\[(?:W/)?($ENTITY_TAG)])"""
        private const val LIST = """\(\s*(?:$CONDITION\s*)++\)"""
        private val condition = Regex(CONDITION)
        private val taggedList = Regex("""(?:($CODED_URL)\s*)?($LIST)""")
        private val wholeHeader = Regex("""\s*(?:(?:$LIST\s*)++|(?:$CODED_URL\s*(?:$LIST\s*)++)++)""")

        /** [subject] looks up a resource tag, which is a Simple-ref. */
        suspend fun parse(value: String, subject: suspend (String) -> Subject): IfHeader {
            if (!wholeHeader.matches(value)) badRequest()
            var current: Subject = Subject.RequestUri
            val lists = taggedList.findAll(value).toList().map { match ->
                val (tag, list) = match.destructured
                if (tag.isNotEmpty()) current = subject(tag.trim('<', '>')) // applies until the next tag
                StateList(current, conditions(list))
            }
            return IfHeader(lists)
        }

        private fun conditions(list: String) = condition.findAll(list).map { match ->
            val (not, token, entityTag) = match.destructured
            StateCondition(not.isNotEmpty(), token.ifEmpty { null }?.trim('<', '>'), entityTag.ifEmpty { null })
        }.toList()
    }
}
