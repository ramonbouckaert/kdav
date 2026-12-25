package io.bouckaert.kdav.storage.zfs

import java.text.Normalizer
import java.text.Normalizer.Form
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Which names a dataset takes for the same, depending on how it was created. */
class NameRulesTest {
    private val composed = "\u00FC"
    private val decomposed = "u\u0308"

    private fun assertSame(rules: NameRules, vararg names: String) {
        for (name in names) assertTrue(rules.canDiffer(name), name)
        assertEquals(1, names.distinctBy { rules.key(it) }.size, names.joinToString())
    }

    @Test
    fun `by default every name is its own`() {
        val rules = NameRules(form = null, ignoresCase = false)
        for (name in listOf("a", composed, decomposed)) {
            assertFalse(rules.canDiffer(name))
            assertEquals(name, rules.key(name))
        }
    }

    @Test
    fun `normalization makes both ways to write an accent the same`() {
        for (form in Form.entries) {
            val rules = NameRules(form, ignoresCase = false)
            assertSame(rules, composed, decomposed)
            assertNotEquals(rules.key("a"), rules.key("A"))
        }
        assertSame(NameRules(Form.NFKD, ignoresCase = false), "fi", "\uFB01")
        assertNotEquals("fi", NameRules(Form.NFD, ignoresCase = false).key("\uFB01"))
    }

    @Test
    fun `case is ignored one character at a time`() {
        val rules = NameRules(form = null, ignoresCase = true)
        assertSame(rules, "Read.me", "READ.ME")
        assertSame(rules, "\u00DC", composed)
        assertNotEquals(rules.key("\u00DF"), rules.key("ss"))
        assertNotEquals(rules.key(composed), rules.key(decomposed))
        assertSame(NameRules(Form.NFD, ignoresCase = true), composed, decomposed, "\u00DC", "U\u0308")
    }

    @Test
    fun `these are the only ASCII characters that can be written in another way`() {
        val others = (128..Character.MAX_CODE_POINT).asSequence()
            .filterNot { it in Character.MIN_SURROGATE.code..Character.MAX_SURROGATE.code }
            .map { Normalizer.normalize(Character.toString(it), Form.NFD) }
        val ascii = others.filter { name -> name.all { it.code < 128 } }.toSet()
        assertEquals(NameRules.LOOKALIKES.map { it.toString() }.toSet(), ascii)
        val rules = NameRules(Form.NFD, ignoresCase = false)
        assertFalse(rules.canDiffer("plain.txt"))
        assertSame(rules, "K", "\u212A")
    }
}
