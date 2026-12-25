package io.bouckaert.kdav.protocol.condition

import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.storage.Resource

/** The `If` header of a request, which is true if any of its [lists] is. */
internal class IfHeader(private val lists: List<StateList>) {
    /** Every lock token in the header counts as submitted, whether or not its condition is true. */
    val lockTokens: Set<String> = lists.flatMap { it.conditions }.mapNotNull { it.lockToken }.toSet()

    /** Evaluates the header, given the current state of the resource at the request's URL. This can use the disk. */
    fun matches(requested: Resource?): Boolean = lists.any { it.matches(requested) }

    companion object {
        // The grammar in RFC 4918 section 10.4.2.
        private const val CODED_URL = """<[^<>\s]+>"""
        private const val CONDITION = """((?i:Not)\s*)?(?:($CODED_URL)|\[(?:W/)?("[^"]*")])"""
        private const val LIST = """\(\s*(?:$CONDITION\s*)+\)"""
        private val condition = Regex(CONDITION)
        private val taggedList = Regex("""(?:($CODED_URL)\s*)?($LIST)""")
        private val wholeHeader = Regex("""\s*(?:(?:$LIST\s*)+|(?:$CODED_URL\s*(?:$LIST\s*)+)+)""")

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
