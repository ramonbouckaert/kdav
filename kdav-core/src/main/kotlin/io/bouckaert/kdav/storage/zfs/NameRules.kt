package io.bouckaert.kdav.storage.zfs

import java.text.Normalizer

/**
 * What a dataset takes for the same name: the [form] of Unicode in which it compares them, if any, and whether it
 * [ignoresCase].
 */
internal class NameRules(private val form: Normalizer.Form?, private val ignoresCase: Boolean) {
    /** Whether something that is stored with another name could be found by this [name]. */
    fun canDiffer(name: String): Boolean = when {
        ignoresCase || form == Normalizer.Form.NFKC || form == Normalizer.Form.NFKD -> true
        form == null -> false
        else -> name.any { it.code >= 128 || it in LOOKALIKES }
    }

    /** The same for all names that are the same to the dataset. */
    fun key(name: String): String {
        val normal = normalize(name)
        return if (ignoresCase) normalize(upperCase(normal)) else normal
    }

    private fun normalize(name: String) = if (form == null) name else Normalizer.normalize(name, form)

    /** One character at a time, as ZFS does it: `ß` does not become `SS`. */
    private fun upperCase(name: String) = buildString {
        name.codePoints().forEach { appendCodePoint(Character.toUpperCase(it)) }
    }

    companion object {
        /** The only ASCII characters that Unicode has twice. The other `K` is the sign for kelvin. */
        const val LOOKALIKES = "K;`"
    }
}
