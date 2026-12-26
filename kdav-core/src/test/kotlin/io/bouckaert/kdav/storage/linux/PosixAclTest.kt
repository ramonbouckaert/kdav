package io.bouckaert.kdav.storage.linux

import io.bouckaert.kdav.storage.Access.Read
import io.bouckaert.kdav.storage.Access.Write
import io.bouckaert.kdav.storage.Grantee
import io.bouckaert.kdav.storage.Grantee.Group
import io.bouckaert.kdav.storage.Grantee.Others
import io.bouckaert.kdav.storage.Grantee.Owner
import io.bouckaert.kdav.storage.Grantee.OwningGroup
import io.bouckaert.kdav.storage.Grantee.User
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PosixAclTest {
    private fun acl(vararg entries: Pair<Grantee, Int>) = PosixAcl(mapOf(*entries))
    private val both = setOf(Read, Write)

    /** `user::rw-,user:7:r--,group::rwx,group:-2:-w-,mask::rw-,other::r--`, as `setfacl` stores it. */
    private val stored = listOf(
        0x02000000,
        0x01000600, 0xffffffff, 0x02000400, 0x07000000, 0x04000700, 0xffffffff,
        0x08000200, 0xfeffffff, 0x10000600, 0xffffffff, 0x20000400, 0xffffffff,
    ).flatMap { word -> listOf(24, 16, 8, 0).map { (word shr it).toByte() } }.toByteArray()

    @Test
    fun `the mask limits everyone but the owner and others`() {
        val expected = acl(Owner to 6, User(7) to 4, OwningGroup to 6, Group(-2) to 2, Others to 4)
        assertEquals(expected, PosixAcl.parse(stored))
    }

    @Test
    fun `an ACL is stored in the order that Linux wants`() {
        val acl = acl(Others to 4, Group(-2) to 2, OwningGroup to 6, User(7) to 4, Owner to 6)
        val expected = stored.clone().also { it[4 + 2 * 8 + 2] = 6 } // the mask has been applied to the group
        assertContentEquals(expected, acl.toByteArray())
        assertEquals(acl, PosixAcl.parse(acl.toByteArray()))
        val many = acl(Owner to 6, OwningGroup to 0, Others to 0, User(-2) to 4, User(9) to 4, User(5) to 4)
        val ids = many.toByteArray().toList().drop(4).chunked(8).filter { it[0] == 2.toByte() }.map { it[4].toInt() }
        assertEquals(listOf(5, 9, -2), ids) // as unsigned numbers
    }

    @Test
    fun `permission bits are an ACL without names`() {
        val acl = PosixAcl.ofMode("100754".toInt(8))
        assertTrue(acl.isMinimal)
        assertEquals("754".toInt(8), acl.mode)
        assertEquals(mapOf(Owner to both, OwningGroup to setOf(Read), Others to setOf(Read)), acl.permissions(false))
        assertFalse(PosixAcl.parse(stored).isMinimal)
    }

    @Test
    fun `a directory is only accessible with permission to search it`() {
        val acl = PosixAcl.ofMode("716".toInt(8))
        assertEquals(mapOf(Owner to both, OwningGroup to emptySet(), Others to emptySet()), acl.permissions(true))
        assertEquals(both, acl.permissions(false)[Others])
    }

    @Test
    fun `permission to execute is kept, and new readers get it if anyone had it`() {
        val script = PosixAcl.ofMode("745".toInt(8))
        val wanted = mapOf(Owner to both, OwningGroup to setOf(Read), Others to setOf(Write), User(7) to setOf(Read))
        // The group could read but not execute it, and that has not changed.
        assertEquals(acl(Owner to 7, OwningGroup to 4, Others to 2, User(7) to 5), script.with(wanted, false))
        val text = PosixAcl.ofMode("644".toInt(8))
        assertEquals(acl(Owner to 6, OwningGroup to 4, Others to 2, User(7) to 4), text.with(wanted, false))
        assertEquals(acl(Owner to 7, OwningGroup to 5, Others to 3, User(7) to 5), text.with(wanted, true))
    }

    @Test
    fun `whoever can read a file can execute it, or else its owner`() {
        val file = acl(Owner to 6, OwningGroup to 0, Others to 4, User(7) to 2, User(8) to 5)
        assertEquals(acl(Owner to 7, OwningGroup to 0, Others to 5, User(7) to 2, User(8) to 5), file.executable())
        assertEquals("120".toInt(8), PosixAcl.ofMode("20".toInt(8)).executable().mode)
    }

    @Test
    fun `permission only to search a directory is kept`() {
        val before = acl(Owner to 7, User(7) to 1, User(8) to 5, OwningGroup to 1, Others to 1)
        val wanted = mapOf(Owner to both, OwningGroup to emptySet(), Others to emptySet())
        assertEquals(acl(Owner to 7, User(7) to 1, OwningGroup to 1, Others to 1), before.with(wanted, true))
        // An entry of their own would give this user less than everyone else.
        val open = wanted + (Others to setOf(Read))
        assertEquals(acl(Owner to 7, OwningGroup to 1, Others to 5), before.with(open, true))
    }

    @Test
    fun `new members give everyone the access that they have to the directory`() {
        // Only the owner can create anything, and the group has no more than others.
        val private = acl(Owner to 7, OwningGroup to 5, Others to 5)
        assertEquals(private, private.forMembers(1, 10))
        // The owner creates something that belongs to another group.
        assertEquals(
            acl(Owner to 7, OwningGroup to 5, Others to 0, Group(10) to 5),
            acl(Owner to 7, OwningGroup to 5, Others to 0).forMembers(1, 10),
        )
        // User 2 creates something, which then belongs to them.
        assertEquals(
            acl(Owner to 7, User(1) to 5, User(2) to 7, OwningGroup to 0, Others to 0),
            acl(Owner to 5, User(2) to 7, OwningGroup to 0, Others to 0).forMembers(1, 10),
        )
        assertEquals(
            acl(Owner to 7, User(1) to 7, OwningGroup to 5, Group(10) to 7, Others to 0),
            acl(Owner to 7, User(1) to 0, OwningGroup to 5, Group(10) to 2 + 1, Others to 0).forMembers(1, 10),
        )
    }

    @Test
    fun `only the version of ACLs that Linux has is understood`() {
        assertFailsWith<IllegalStateException> { PosixAcl.parse(stored.clone().also { it[0] = 3 }) }
    }

    @Test
    fun `an unknown kind of entry is ignored`() {
        val unknown = byteArrayOf(0x40, 0, 7, 0, -1, -1, -1, -1)
        assertEquals(PosixAcl.parse(stored), PosixAcl.parse(stored + unknown))
    }

    @Test
    fun `whoever is not mentioned loses access`() {
        assertEquals(
            acl(Owner to 6, OwningGroup to 0, Others to 0, User(7) to 1),
            acl(Owner to 6, OwningGroup to 4, Others to 4, User(7) to 1).with(mapOf(Owner to both), false),
        )
    }
}
