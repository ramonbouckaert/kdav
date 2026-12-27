package io.bouckaert.kdav.fuse

/** A request as a [FakeServer] has received it. The request line and the fields are in [head]. */
internal class Request(val head: String, val body: String) {
    val method = head.substringBefore(' ')

    /** What stands for the URL in the request line. */
    val target = head.substringAfter(' ').substringBefore(' ')

    /** The values of all fields with this [name]. */
    fun all(name: String): List<String> = head.lines().drop(1)
        .filter { it.substringBefore(':').equals(name, ignoreCase = true) }
        .map { it.substringAfter(':').trim() }

    /** The value of the field with this [name], or null if there is none. */
    operator fun get(name: String): String? = all(name).also { check(it.size < 2) { it } }.singleOrNull()

    override fun toString() = "$method $target"
}
