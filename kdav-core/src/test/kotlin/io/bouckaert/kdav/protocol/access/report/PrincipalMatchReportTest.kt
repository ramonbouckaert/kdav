package io.bouckaert.kdav.protocol.access.report

import io.bouckaert.kdav.ALICE
import io.bouckaert.kdav.BOB
import io.bouckaert.kdav.aclTest
import io.bouckaert.kdav.setProperty
import kotlin.test.Test
import kotlin.test.assertEquals

class PrincipalMatchReportTest {
    @Test
    fun `only a readable member whose property leads to the current user matches`() = aclTest {
        fun href(url: String) = "<x:x><href>$url</href></x:x>"
        val properties = mapOf(
            "/match" to href(ALICE), "/also" to "<x:x><href>::</href><href> $ALICE </href></x:x>",
            "/hidden" to href(ALICE), "/other" to href(BOB), "/root" to href("/"), "/invalid" to href("::"),
            "/number" to href("/c/61001"), "/elsewhere" to href("http://example.com$ALICE"),
            "/text" to "<x:x>$ALICE</x:x>",
        )
        for ((path, property) in properties) {
            send("PUT", path, "x")
            setProperty(path, property)
        }
        send("PUT", "/none", "x")
        directory.resolve("hidden").toFile().setReadable(false)
        val body = "<principal-match xmlns='DAV:'><principal-property><x xmlns='urn:x'/></principal-property>" +
            "</principal-match>"
        assertEquals(listOf("/also", "/match"), multiStatus(send("REPORT", "/", body)).hrefs)
    }
}
