package io.bouckaert.kdav.protocol.content

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MemberNamesTest {
    private fun names(slug: String?, count: Int = 2) = memberNames(slug).take(count).toList()

    @Test
    fun `a number goes before what looks like an extension`() {
        assertEquals(listOf("a.txt", "a-2.txt"), names("a.txt"))
        assertEquals(listOf("a", "a-2"), names("a"))
        assertEquals(listOf("htaccess", "htaccess-2"), names(".htaccess"))
        val sentence = "Version 1.0 of the whole document"
        assertEquals(listOf(sentence, "$sentence-2"), names(sentence))
    }

    @Test
    fun `a name that is too long is cut between characters`() {
        for (character in listOf("a", "é", "\uD83D\uDE00")) for (extension in listOf("", ".txt")) {
            val name = names(character.repeat(300) + extension, 1).single()
            assertTrue(name.endsWith(extension))
            assertEquals("", name.removeSuffix(extension).replace(character, ""), name)
            assertTrue(name.toByteArray().size in 197..200, name)
        }
    }

    @Test
    fun `there is always another name`() {
        for (slug in listOf(null, "", " . ", "a.txt")) {
            val names = names(slug, 200)
            assertEquals(200, names.toSet().size)
            assertFalse(names.any { it.isEmpty() || it.startsWith('.') })
        }
    }
}
