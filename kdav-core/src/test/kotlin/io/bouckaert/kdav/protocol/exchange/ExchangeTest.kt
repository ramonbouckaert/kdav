package io.bouckaert.kdav.protocol.exchange

import io.bouckaert.kdav.place
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.webDavTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ExchangeTest {
    @Test
    fun `a request looks for its target only once`() {
        val found = mutableListOf<ResourcePath>()
        webDavTest(
            wrap = { store ->
                object : ResourceStore by store {
                    override suspend fun find(path: ResourcePath): Resource? {
                        found += path
                        return store.find(path)
                    }
                }
            },
        ) {
            orderedCollection("/c", "a", "b")
            /** How often the target is looked up. */
            suspend fun lookups(
                method: String,
                path: String,
                vararg headers: Pair<String, String>,
                body: String? = null,
            ): Int {
                found.clear()
                assertTrue(status(method, path, *headers, body = body) in 200..299, method)
                return found.count { it.segments == path.split('/').filter(String::isNotEmpty) }
            }
            val update = "<propertyupdate xmlns='DAV:'><set><prop><p xmlns='urn:x'>1</p></prop></set></propertyupdate>"
            val order = "<orderpatch xmlns='DAV:'>${place("b", "<first/>")}</orderpatch>"
            val lookups = mapOf(
                "PROPPATCH" to lookups("PROPPATCH", "/c/a", body = update),
                "ORDERPATCH" to lookups("ORDERPATCH", "/c/", body = order),
                "POST" to lookups("POST", "/c/", body = "x"),
                "OPTIONS" to lookups("OPTIONS", "/c/a"),
                "COPY" to lookups("COPY", "/c/a", "Destination" to "/copy"),
                "MOVE" to lookups("MOVE", "/c/a", "Destination" to "/moved"),
            )
            assertEquals(lookups.mapValues { 1 }, lookups)
        }
    }

    @Test
    fun `it matters more that something is missing than what is wrong with the request`() = webDavTest {
        for (method in listOf("PROPPATCH", "ORDERPATCH")) assertEquals(404, status(method, "/a", body = "<"), method)
        for (method in listOf("COPY", "MOVE")) assertEquals(404, status(method, "/a"), method)
    }
}
