package io.bouckaert.kdav

import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.SystemGroup
import io.bouckaert.kdav.storage.SystemUser

// Linux distributions give these numbers to nobody. If whoever runs the tests had one, everything would belong to them.
private val staff = SystemGroup(500, "staff")
private val aliceOnLinux = SystemUser(61001, "alice", 61001, listOf(SystemGroup(61001, "alice"), staff))
private val bobOnLinux = SystemUser(61002, "bob", 500, listOf(staff))

/** `alice-phone` has the same Linux user as `alice`. */
private val users = mapOf("alice" to aliceOnLinux, "alice-phone" to aliceOnLinux, "bob" to bobOnLinux)

/**
 * Runs [test] with users whose names are in the `X-User` header, or [defaultUser] without one. Their Linux users
 * need not exist, because this never acts as them. `LinuxUsersTest` in `kdav-server` does.
 */
fun pretendUsersTest(
    mount: String = "/",
    defaultUser: String? = null,
    test: suspend WebDavTestScope.() -> Unit,
) = webDavTest(
    mount = mount,
    wrap = { store ->
        object : ResourceStore by store {
            override fun actingAs(user: User): ResourceStore = this
        }
    },
    users = users.map { (name, systemUser) -> User(name, systemUser) },
    user = { call -> (call.request.headers["X-User"] ?: defaultUser)?.let { User(it, users.getValue(it)) } },
    test = test,
)

/** A PROPFIND by [user], or by nobody, for the properties that [content] asks for. */
suspend fun WebDavTestScope.propfindAs(user: String?, path: String, content: String): MultiStatus =
    multiStatus(
        send("PROPFIND", path, "<propfind xmlns='DAV:'>$content</propfind>") {
            headers["Depth"] = "0"
            if (user != null) headers["X-User"] = user
        },
    )
