package io.bouckaert.kdav.server

import io.bouckaert.kdav.LoginMethod
import io.bouckaert.kdav.PasswordHash
import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.storage.SystemUser
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.createDirectory
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

class ConfigTest {
    @TempDir
    lateinit var directory: Path

    private val self = System.getProperty("user.name")
    private val hash = PasswordHash.of("alice", "secret")
    private val password = """"password": { "SHA-256": "${hash.sha256}" }"""

    private fun read(content: String, permissions: String = "rw-r-----"): Config {
        val root = directory.resolve("root")
        if (!Files.exists(root)) root.createDirectory()
        val file = directory.resolve("config.json")
        file.writeText(content.replace("ROOT", "$root"))
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString(permissions))
        return Config.read(file)
    }

    private fun users(vararg users: String, more: String = "") =
        """{ "root": "ROOT", "users": [${users.joinToString()}] $more }"""

    @Test
    fun `only the root is needed`() {
        val config = read("""{ "root": "ROOT" }""", "rw-r--r--")
        assertEquals("127.0.0.1" to 8080, config.host to config.port)
        assertEquals(emptyList(), config.accounts())
    }

    @Test
    fun `a user has a Linux user, authentication methods and restrictions`() {
        val rules = """{ "actions": ["read"], "paths": "/|/a\\.b/.*" }, { "actions": ["write", "write-acl"] }"""
        val more = """, "authentication": ["basic", "digest"], "allow": [$rules], "userAgent": "App/.*""""
        val content = users(
            """{ "name": "alice", "linuxUser": "$self", $password }""",
            """{ "name": "bob", "linuxUser": "root", $password $more }""",
            more = """, "behindHttpsProxy": true""",
        )
        val (alice, bob) = read(content).accounts()
        assertEquals("alice", alice.user.name)
        assertEquals(SystemUser.find(self).id, alice.user.systemUser!!.id)
        assertEquals(setOf(LoginMethod.Digest), alice.methods)
        assertNull(alice.user.allowed)
        assertNull(alice.userAgent)
        assertEquals(hash.sha256, alice.password.sha256)
        assertEquals(0, bob.user.systemUser!!.id)
        assertEquals(LoginMethod.entries.toSet(), bob.methods)
        assertEquals("App/.*", bob.userAgent!!.pattern)
        val (read, write) = bob.user.allowed!!
        assertEquals(setOf(Privilege.ReadContent, Privilege.ReadProperties), read.privileges)
        val paths = listOf("/", "/a.b/", "/a.b/x\ny", "/a", "/a-b/", "/c/a.b/").filter { read.paths!!.matches(it) }
        assertEquals(listOf("/", "/a.b/", "/a.b/x\ny"), paths)
        assertEquals(Privilege.entries.toSet() - read.privileges, write.privileges)
        assertNull(write.paths)
    }

    @Test
    fun `each action allows only what it says`() {
        fun allowed(rules: String): List<Set<Privilege>> {
            val user = """{ "name": "a", "linuxUser": "$self", $password, "allow": [$rules] }"""
            return read(users(user)).accounts().single().user.allowed!!.map { it.privileges }
        }

        val parts = mapOf(
            "write-content" to Privilege.WriteContent, "write-properties" to Privilege.WriteProperties,
            "bind" to Privilege.Bind, "unbind" to Privilege.Unbind,
        )
        val single = parts + mapOf(
            "read-content" to Privilege.ReadContent, "list" to Privilege.ReadProperties,
            "write-acl" to Privilege.WriteAcl,
        )
        for ((name, privilege) in single) {
            assertEquals(listOf(setOf(privilege)), allowed("""{ "actions": ["$name"] }"""), name)
        }
        // Not to give others access. That has to be allowed by its name.
        assertEquals(listOf(parts.values.toSet()), allowed("""{ "actions": ["write"] }"""))
        assertEquals(emptyList(), allowed(""))
    }

    @Test
    fun `mistakes are explained`() {
        fun user(name: String = "alice", linuxUser: String = self, more: String = "") =
            """{ "name": "$name", "linuxUser": "$linuxUser", $password $more }"""

        val mistakes = mapOf(
            "" to "is not valid",
            "{}" to "root",
            """{ "root": "ROOT", "prot": 80 }""" to "prot",
            """{ "root": "/nonexistent" }""" to "/nonexistent",
            """{ "root": "ROOT/.." }""" to "must not be inside",
            """{ "root": "ROOT", "host": "0.0.0.0" }""" to "Without \"users\"",
            """{ "root": "ROOT", "host": "no-such-host.invalid" }""" to "no-such-host.invalid",
            """{ "root": "ROOT", "port": 65536 }""" to "65536",
            """{ "root": "ROOT", "port": -1 }""" to "-1",
            users(user(), user()) to "two users called alice",
            users(user(name = "a:b")) to "a:b",
            users(user(more = """, "nme": 1""")) to "nme",
            users(user(linuxUser = "no-such-user")) to "no Linux user called no-such-user",
            users(user(more = """, "allow": [{ "actions": ["everything"] }]""")) to "everything",
            users(user(more = """, "allow": [{ "actions": [] }]""")) to "\"actions\" is empty",
            users(user(more = """, "allow": [{ "paths": "/" }]""")) to "actions",
            users(user(more = """, "allow": [{ "actions": ["read"], "path": "/" }]""")) to "'path'",
            users(user(more = """, "allow": [{ "actions": ["read"], "paths": "/(a" }]""")) to
                "\"paths\" is not a regular expression: Unclosed group",
            users(user(more = """, "allow": [{ "actions": ["read"], "paths": "photos/.*" }]""")) to
                "every path starts with a slash",
            users(user(more = """, "userAgent": "(a"""")) to
                "\"userAgent\" is not a regular expression: Unclosed group",
            // Older versions had these. If they were ignored, the user could do everything.
            users(user(more = """, "deny": ["write"]""")) to "'deny'",
            users(user(more = """, "paths": "/"""")) to "'paths'",
            users(user(more = """, "authentication": []""")) to "\"authentication\" is empty",
            users(user(more = """, "authentication": ["basic"]""")) to "HTTPS",
            users("""{ "name": "a", "linuxUser": "$self", "password": { "SHA-256": "secret" } }""") to "64 characters",
        )
        for ((content, explanation) in mistakes) {
            val e = assertFailsWith<ConfigException>(content) { read(content).accounts() }
            assertContains(e.message!!, explanation)
            assertFalse(hash.sha256.take(8) in e.message!!, "It shows the password: ${e.message}")
        }
    }

    @Test
    fun `passwords must be kept private`() {
        val content = users("""{ "name": "alice", "linuxUser": "$self", $password }""")
        val e = assertFailsWith<ConfigException> { read(content, "rw-r--r--") }
        assertContains(e.message!!, "chmod")
    }

    @Test
    fun `everything can be set`() {
        val user = """{
            "name": "alice", "linuxUser": "$self", "authentication": ["digest"], "allow": [{ "actions": ["read"] }],
            "password": { "SHA-256": "${hash.sha256}", "MD5": "${hash.md5}" }
        }"""
        val config = read(
            """{ "root": "ROOT", "host": "0.0.0.0", "port": 80, "behindHttpsProxy": false, "users": [$user] }""",
        )
        assertEquals("0.0.0.0" to 80, config.host to config.port)
        assertFalse(config.behindHttpsProxy)
        assertEquals(hash.md5, config.accounts().single().password.md5)
    }

    @Test
    fun `everything that is needed is asked for`() {
        for (missing in listOf("name", "linuxUser", "password")) {
            val all = mapOf(
                "name" to "\"name\": \"alice\"",
                "linuxUser" to "\"linuxUser\": \"$self\"",
                "password" to password,
            )
            val user = (all - missing).values.joinToString()
            val e = assertFailsWith<ConfigException>(missing) { read(users("{ $user }")) }
            assertContains(e.message!!, "'$missing'")
        }
        val e = assertFailsWith<ConfigException> {
            read(users("""{ "name": "alice", "linuxUser": "$self", "password": { "MD5": "${hash.md5}" } }"""))
        }
        assertContains(e.message!!, "SHA-256")
    }

    @Test
    fun `a file that cannot be read`() {
        val e = assertFailsWith<ConfigException> { Config.read(directory.resolve("missing.json")) }
        assertContains(e.message!!, "README.md")
    }
}
