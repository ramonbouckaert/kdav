package io.bouckaert.kdav.protocol.condition

import io.bouckaert.kdav.webDavTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** `If` headers that could harm the server. What they mean is tested in `standards`. */
class IfHeaderTest {
    /** Netty accepts no longer ones than these, which are about 8 KB. */
    @Test
    fun `a header can be as long as the server accepts`() = webDavTest {
        send("PUT", "/a", "x")
        val etag = send("HEAD", "/a").headers["ETag"]!!
        suspend fun status(condition: String) = send("GET", "/a") { headers["If"] = condition }.status.value

        val conditions = "Not <a>".repeat(1100)
        val lists = "(<a>)".repeat(1500)
        assertEquals(200, status("($conditions)"))
        assertEquals(412, status("($conditions <a>)"))
        assertEquals(200, status("$lists([$etag])"))
        assertEquals(200, status("</a>$lists([$etag])"))
        for (unfinished in listOf("($conditions", "$lists(", "</a>$lists</a>")) assertEquals(400, status(unfinished))
    }
}
