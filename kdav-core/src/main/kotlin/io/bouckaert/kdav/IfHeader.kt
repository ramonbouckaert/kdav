package io.bouckaert.kdav

import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.SYNC_TOKEN_PREFIX
import io.ktor.http.HttpStatusCode
import io.ktor.util.AttributeKey

// The grammar in RFC 4918 section 10.4.2.
private const val CODED_URL = """<[^<>\s]+>"""
private const val CONDITION = """((?i:Not)\s*)?(?:($CODED_URL)|\[(?:W/)?("[^"]*")])"""
private const val LIST = """\(\s*(?:$CONDITION\s*)+\)"""
private val condition = Regex(CONDITION)
private val taggedList = Regex("""(?:($CODED_URL)\s*)?($LIST)""")
private val ifHeader = Regex("""\s*(?:(?:$LIST\s*)+|(?:$CODED_URL\s*(?:$LIST\s*)+)+)""")

/** The `If` header of a request, which is true if any of its [lists] is. */
internal class IfHeader(private val lists: List<StateList>) {
    /** Conditions that must all hold for one resource. */
    class StateList(val subject: Subject, val conditions: List<Condition>) {
        fun matches(resource: Resource?) = conditions.all { it.matches(resource) }
    }

    /** What a list applies to. A null resource is unmapped, or outside this WebDAV tree. */
    sealed interface Subject {
        data object RequestUri : Subject

        class Other(val resource: Resource?) : Subject
    }

    /** Has either a [stateToken] or an [entityTag]. */
    class Condition(private val isNegated: Boolean, val stateToken: String?, private val entityTag: String?) {
        fun matches(resource: Resource?): Boolean {
            val hasState = when {
                stateToken == null -> resource?.etag == entityTag
                isSyncToken(stateToken) -> resource?.sync?.isCurrent(stateToken) == true // RFC 6578 section 5
                else -> resource?.locks.orEmpty().any { it.token == stateToken }
            }
            return hasState != isNegated
        }
    }

    private val stateTokens = lists.flatMap { it.conditions }.mapNotNull { it.stateToken }.toSet()

    /** Every lock token in the header counts as submitted, whether or not its condition is true. */
    val lockTokens: Set<String> = stateTokens.filterNot { isSyncToken(it) }.toSet()

    /** Evaluates the header, given the current state of the resource at the request's URL. This can use the disk. */
    fun matches(requested: Resource?): Boolean = lists.any { list ->
        when (val subject = list.subject) {
            Subject.RequestUri -> list.matches(requested)
            is Subject.Other -> list.matches(subject.resource)
        }
    }

    companion object {
        val KEY = AttributeKey<IfHeader>("kdav.If")

        private fun isSyncToken(token: String) = token.startsWith(SYNC_TOKEN_PREFIX)

        /** [subject] looks up a resource tag, which is a Simple-ref. */
        inline fun parse(value: String, subject: (String) -> Subject): IfHeader {
            if (!ifHeader.matches(value)) throw DavException(HttpStatusCode.BadRequest)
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
            Condition(not.isNotEmpty(), token.ifEmpty { null }?.trim('<', '>'), entityTag.ifEmpty { null })
        }.toList()
    }
}
