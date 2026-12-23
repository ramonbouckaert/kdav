package io.bouckaert.kdav

import io.bouckaert.kdav.storage.Resource
import io.ktor.http.HttpStatusCode
import io.ktor.util.AttributeKey

// The grammar in RFC 4918 section 10.4.2.
private const val CODED_URL = """<[^<>\s]+>"""
private const val CONDITION = """((?i:Not)\s*)?(?:$CODED_URL|\[(?:W/)?("[^"]*")])"""
private const val LIST = """\(\s*(?:$CONDITION\s*)+\)"""
private val condition = Regex(CONDITION)
private val taggedList = Regex("""(?:($CODED_URL)\s*)?($LIST)""")
private val ifHeader = Regex("""\s*(?:(?:$LIST\s*)+|(?:$CODED_URL\s*(?:$LIST\s*)+)+)""")

/** The `If` header of a request, which is true if any of its [lists] is. */
internal class IfHeader(private val lists: List<StateList>) {
    /** Conditions that must all hold for one resource. */
    class StateList(val subject: Subject, private val conditions: List<Condition>) {
        fun matches(resource: Resource?) = conditions.all { it.matches(resource) }
    }

    /** What a list applies to. A null resource is unmapped, or outside this WebDAV tree. */
    sealed interface Subject {
        data object RequestUri : Subject

        class Other(val resource: Resource?) : Subject
    }

    /** A null [entityTag] stands for a state token. Those are lock tokens, and without locking none can match. */
    class Condition(private val isNegated: Boolean, private val entityTag: String?) {
        fun matches(resource: Resource?) = (entityTag != null && entityTag == resource?.etag) != isNegated
    }

    /** Evaluates the header, given the current state of the resource at the request's URL. */
    fun matches(requested: Resource?): Boolean = lists.any { list ->
        when (val subject = list.subject) {
            Subject.RequestUri -> list.matches(requested)
            is Subject.Other -> list.matches(subject.resource)
        }
    }

    companion object {
        val KEY = AttributeKey<IfHeader>("kdav.If")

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
            Condition(match.groupValues[1].isNotEmpty(), match.groupValues[2].ifEmpty { null })
        }.toList()
    }
}
