package io.bouckaert.kdav.protocol.access.acl

import io.bouckaert.kdav.acl
import io.bouckaert.kdav.aclError
import io.bouckaert.kdav.aclTest
import io.bouckaert.kdav.grant
import io.bouckaert.kdav.protocol.failure.DavException
import io.bouckaert.kdav.storage.Access
import io.bouckaert.kdav.storage.Grantee
import io.bouckaert.kdav.storage.Permissions
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Compares POSIX ACLs with ACLs as RFC 3744 section 6 evaluates them, for every user who could make a difference. */
class AccessControlTest {
    private class Person(val id: Int, val groups: Set<Int>) {
        override fun toString() = "user $id in $groups"
    }

    private val owner = 1
    private val owningGroup = 10
    private val named = listOf(Grantee.User(owner), Grantee.User(2), Grantee.User(3)) +
        listOf(owningGroup, 11, 12).map { Grantee.Group(it) }
    private val basic = listOf(Grantee.Owner, Grantee.OwningGroup, Grantee.Others)

    /** The owner, users who can be named, and one who never is, in every combination of groups. */
    private val people = listOf(owner, 2, 3, 4).flatMap { id ->
        (0 until 8).map { bits -> Person(id, setOf(10, 11, 12).filter { bits shr (it - 10) and 1 == 1 }.toSet()) }
    }

    private fun matches(person: Person, grantee: Grantee) = when (grantee) {
        Grantee.Owner -> person.id == owner
        is Grantee.User -> person.id == grantee.id
        Grantee.OwningGroup -> owningGroup in person.groups
        is Grantee.Group -> grantee.id in person.groups
        Grantee.Others -> true
    }

    /** What Linux allows (see `man 5 acl`). */
    private fun posix(person: Person, entries: Map<Grantee, Set<Access>>): Set<Access> {
        if (person.id == owner) return entries[Grantee.Owner].orEmpty()
        entries[Grantee.User(person.id)]?.let { return it }
        val groups = entries.filterKeys { (it is Grantee.Group || it == Grantee.OwningGroup) && matches(person, it) }
        return if (groups.isEmpty()) entries[Grantee.Others].orEmpty() else groups.values.flatten().toSet()
    }

    private fun evaluate(person: Person, aces: List<Ace>): Set<Access> = Access.entries.filter { access ->
        aces.firstOrNull { access in it.access && matches(person, it.grantee) }?.isGrant == true
    }.toSet()

    private fun Random.access() = Access.entries.filter { nextBoolean() }.toSet()

    @Test
    fun `reported ACEs give everyone the access that POSIX does`() {
        val random = Random(1)
        repeat(5_000) {
            val grantees = basic + named.filter { random.nextInt(3) == 0 }
            val entries = grantees.associateWith { random.access() }
            val aces = Permissions(owner, owningGroup, entries).aces()
            for (person in people) {
                assertEquals(posix(person, entries), evaluate(person, aces), "$person with $entries as $aces")
            }
            // Sending them back must work, and change nothing.
            val again = permissionsFor(aces)
            for (person in people) assertEquals(posix(person, entries), posix(person, again), "$person with $entries")
        }
    }

    @Test
    fun `nobody gets more access than was asked for`() {
        val random = Random(2)
        var accepted = 0
        repeat(20_000) {
            val grantees = basic + named - Grantee.User(owner) // the request turns that into the owner
            val aces = List(random.nextInt(1, 6)) {
                Ace(grantees.random(random), random.nextInt(3) > 0, random.access())
            }.filter { it.access.isNotEmpty() }
            val entries = try {
                permissionsFor(aces)
            } catch (e: DavException) {
                assertEquals("no-ace-conflict", e.condition)
                return@repeat
            }
            accepted++
            for (person in people) {
                val (expected, actual) = evaluate(person, aces) to posix(person, entries)
                assertTrue(expected.containsAll(actual), "$person gets $actual, not $expected, from $aces")
                // Only somebody with an entry of their own can have less, because of what their groups have.
                val hasOwnEntry = person.id == owner || Grantee.User(person.id) in entries
                if (!hasOwnEntry || person.groups.isEmpty()) assertEquals(expected, actual, "$person with $aces")
            }
        }
        assertTrue(accepted > 10_000, "only $accepted accepted")
    }

    @Test
    fun `only the deny ACEs that make a difference are reported`() {
        val all = Access.entries.toSet()
        val read = setOf(Access.Read)
        val entries = mapOf(Grantee.Owner to all, Grantee.OwningGroup to read, Grantee.Others to emptySet())
        assertTrue(Permissions(owner, owningGroup, entries).aces().all { it.isGrant })
        val shared = entries + (Grantee.Group(11) to all) + (Grantee.User(2) to read)
        val denied = Permissions(owner, owningGroup, shared).aces().filterNot { it.isGrant }
        assertEquals(listOf(Ace(Grantee.User(2), false, setOf(Access.Write))), denied)
    }

    @Test
    fun `an ACL that nobody is in has no ACEs`() {
        assertEquals(emptyList(), Permissions(1, 10, emptyMap()).aces())
    }

    @Test
    fun `an ACE can only be for a principal that can be stored`() = aclTest {
        send("PUT", "/a", "x")
        val group = "/.kdav-principals/groups"
        for (principal in listOf("displayname", "$group/4000000", "authenticated")) {
            assertEquals("allowed-principal", aclError("/a", grant(principal, "read")), principal)
        }
        assertEquals("recognized-principal", aclError("/a", grant("$group/none", "read")))
        val nobody = "<ace><principal><property/></principal><grant><privilege><read/></privilege></grant></ace>"
        assertEquals(400, acl("/a", nobody).status.value)
        // The group of the file can be named, even if the user is not in it.
        val own = checkNotNull(Files.getAttribute(directory.resolve("a"), "unix:gid"))
        assertEquals(200, acl("/a", grant("$group/$own", "read")).status.value)
    }
}
