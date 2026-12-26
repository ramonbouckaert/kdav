package io.bouckaert.kdav

import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import org.w3c.dom.Element
import javax.xml.namespace.QName
import kotlin.test.assertEquals

const val ALICE = "/.kdav-principals/users/61001"
const val BOB = "/.kdav-principals/users/61002"
const val STAFF = "/.kdav-principals/groups/500"

/** Runs [test] as the pretend user alice. In Linux, everything belongs to whoever runs the tests. */
fun aclTest(test: suspend WebDavTestScope.() -> Unit) = pretendUsersTest(defaultUser = "alice", test = test)

/**
 * An ACE in the `DAV:` namespace. [principal] is a URL, `all` or a similar element, or the name of a property.
 * [privileges] are separated by spaces.
 */
fun ace(principal: String, action: String, privileges: String, more: String = ""): String =
    "<ace><principal>${principalXml(principal)}</principal>" +
        "<$action>${privileges.split(' ').joinToString("") { "<privilege><$it/></privilege>" }}</$action>$more</ace>"

private fun principalXml(principal: String) = when {
    '/' in principal -> "<href>$principal</href>"
    principal in setOf("all", "authenticated", "unauthenticated", "self") -> "<$principal/>"
    else -> "<property><$principal/></property>"
}

fun grant(principal: String, privileges: String) = ace(principal, "grant", privileges)

fun deny(principal: String, privileges: String) = ace(principal, "deny", privileges)

/** An ACL request. */
suspend fun WebDavTestScope.acl(path: String, vararg aces: String, headers: Map<String, String> = emptyMap()) =
    send("ACL", path, "<acl xmlns='DAV:'>${aces.joinToString("")}</acl>") {
        headers.forEach { (name, value) -> this.headers[name] = value }
    }

/** An ACL request that must succeed. */
suspend fun WebDavTestScope.setAcl(path: String, vararg aces: String) =
    assertEquals(200, acl(path, *aces).status.value, "ACL $path")

/** Why an ACL request is refused. */
suspend fun WebDavTestScope.aclError(path: String, vararg aces: String): String {
    val response = acl(path, *aces)
    assertEquals(403, response.status.value)
    return error(response).first
}

/** The one property of what is at [path]. */
suspend fun WebDavTestScope.property(path: String, name: String, namespace: String = "DAV:"): Element {
    val body = "<propfind xmlns='DAV:'><prop><$name xmlns='$namespace'/></prop></propfind>"
    val result = propfind(path, body = body)
    return result.properties(result.hrefs.single()).getValue(QName(namespace, name))
}

suspend fun WebDavTestScope.hrefs(path: String, name: String): List<String> =
    property(path, name).childElements.onEach { assertEquals(dav("href"), it.qName) }.map { it.textContent }

/** The names of the privileges in [element], after checking that it has nothing else. */
fun privileges(element: Element): String = element.childElements.joinToString(" ") {
    assertEquals(dav("privilege"), it.qName)
    it.childElements.single().localName
}

/** The value of `DAV:acl` as lines like `owner grant read write`, with the arguments of [ace] in the same order. */
suspend fun WebDavTestScope.aces(path: String): List<String> = property(path, "acl").childElements.map { ace ->
    assertEquals(dav("ace"), ace.qName)
    val (principal, action) = ace.childElements
    assertEquals(dav("principal"), principal.qName)
    val identified = principal.childElements.single()
    val name = when (identified.localName) {
        "href" -> identified.textContent
        "property" -> identified.childElements.single().localName
        else -> identified.localName
    }
    val more = ace.childElements.drop(2).joinToString("") { " " + it.localName }
    "$name ${action.localName} ${privileges(action)}$more"
}

/** The ACEs that a request can change. */
suspend fun WebDavTestScope.changeableAces(path: String): List<String> =
    aces(path).filterNot { it.endsWith(" protected") }

/** What a request with insufficient privileges would have needed, as pairs of a URL and the name of a privilege. */
suspend fun neededPrivileges(response: HttpResponse): List<Pair<String, String>> {
    assertEquals(403, response.status.value)
    val error = parseXml(response.bodyAsBytes())
    assertEquals(dav("error"), error.qName)
    return neededPrivileges(error)
}

fun neededPrivileges(error: Element): List<Pair<String, String>> {
    val needed = error.childElements.single()
    assertEquals(dav("need-privileges"), needed.qName)
    return needed.childElements.map {
        assertEquals(dav("resource"), it.qName)
        assertEquals(listOf(dav("href"), dav("privilege")), it.childElements.map { child -> child.qName })
        it.childElements[0].textContent to it.childElements[1].childElements.single().localName
    }
}
