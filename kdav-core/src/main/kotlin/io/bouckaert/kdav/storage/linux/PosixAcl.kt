package io.bouckaert.kdav.storage.linux

import io.bouckaert.kdav.storage.Access
import io.bouckaert.kdav.storage.Grantee
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val VERSION = 2
private const val ENTRY_SIZE = 8

/** The ID of entries that are not for a particular user or group. */
private const val NO_ID = -1

// The kinds of entry, in the order that Linux wants them.
private const val OWNER = 0x01
private const val USER = 0x02
private const val OWNING_GROUP = 0x04
private const val GROUP = 0x08
private const val MASK = 0x10
private const val OTHERS = 0x20

private const val READ = 4
private const val WRITE = 2
private const val EXECUTE = 1

/**
 * A POSIX ACL (see `man 5 acl`). For each of the [entries] it has the bits that count, after applying the mask. The
 * order of the entries makes no difference.
 */
internal data class PosixAcl(private val entries: Map<Grantee, Int>) {
    /** Whether the permission bits that every file has are enough for this. */
    val isMinimal: Boolean get() = entries.keys.none { it is Grantee.Named }

    /** The same as permission bits. Only for an ACL that [isMinimal]. */
    val mode: Int get() = (bits(Grantee.Owner) shl 6) or (bits(Grantee.OwningGroup) shl 3) or bits(Grantee.Others)

    private fun bits(grantee: Grantee) = entries[grantee] ?: 0

    /** What the ACL allows. A directory is of little use without permission to search it, so that is needed too. */
    fun permissions(isDirectory: Boolean): Map<Grantee, Set<Access>> = entries.mapValues { (_, bits) ->
        val isUsable = !isDirectory || bits and EXECUTE != 0
        Access.entries.filterTo(mutableSetOf()) { isUsable && bits and it.bit != 0 }
    }

    /**
     * An ACL that allows what [permissions] say. The permission to execute a file, or only to search a directory, is
     * not among them. Whoever had that keeps it, and anyone new can execute a file if somebody could before, like
     * `X` in `setfacl`.
     */
    fun with(permissions: Map<Grantee, Set<Access>>, isDirectory: Boolean): PosixAcl {
        val isExecutable = entries.values.any { it and EXECUTE != 0 }

        fun bits(grantee: Grantee, access: Set<Access>): Int {
            val previous = bits(grantee)
            val canExecute = when {
                access.isEmpty() -> previous == EXECUTE
                isDirectory -> true
                Access.Read !in access -> false
                previous and READ != 0 -> previous and EXECUTE != 0
                else -> isExecutable
            }
            return access.sumOf { it.bit } + if (canExecute) EXECUTE else 0
        }

        val basic = listOf(Grantee.Owner, Grantee.OwningGroup, Grantee.Others)
        // Unless everyone may do more, users and groups that can only search or execute keep that.
        val kept = if (permissions[Grantee.Others].isNullOrEmpty()) {
            entries.filter { (grantee, bits) -> grantee is Grantee.Named && bits == EXECUTE }.keys
        } else {
            emptySet()
        }
        return PosixAcl((basic + kept + permissions.keys).associateWith { bits(it, permissions[it].orEmpty()) })
    }

    /** For a file, the same with permission to execute it for everybody who can read it, or else for the owner. */
    fun executable(): PosixAcl {
        val readers = entries.filterValues { it and READ != 0 }.keys.ifEmpty { setOf(Grantee.Owner) }
        return PosixAcl(entries.mapValues { (grantee, bits) -> if (grantee in readers) bits or EXECUTE else bits })
    }

    /**
     * The default ACL for a directory with this ACL, which gives everyone the same access to what is created in it.
     * That may belong to another user and group than the directory, whose [owner] and [group] must therefore be named.
     */
    fun forMembers(owner: Int, group: Int): PosixAcl {
        val result = entries.toMutableMap()
        val toCreate = WRITE or EXECUTE
        val canOthersCreate = (entries - Grantee.Owner - Grantee.User(owner)).values.any { it and toCreate == toCreate }
        if (canOthersCreate) {
            result[Grantee.User(owner)] = bits(Grantee.Owner)
            // Whoever creates something can always change its permissions, so there is no point in limiting them.
            result[Grantee.Owner] = READ or WRITE or EXECUTE
        }
        if (bits(Grantee.OwningGroup) != bits(Grantee.Others)) {
            result.merge(Grantee.Group(group), bits(Grantee.OwningGroup), Int::or)
        }
        return PosixAcl(result)
    }

    /** The content of `system.posix_acl_access` or `system.posix_acl_default`. */
    fun toByteArray(): ByteArray {
        val buffer = ByteBuffer.allocate(Int.SIZE_BYTES + ENTRY_SIZE * (entries.size + 1))
            .order(ByteOrder.LITTLE_ENDIAN).putInt(VERSION)

        fun put(tag: Int, bits: Int, id: Int = NO_ID) =
            buffer.putShort(tag.toShort()).putShort(bits.toShort()).putInt(id)

        fun putNamed(tag: Int, grantees: List<Grantee.Named>) {
            for (grantee in grantees.sortedBy { it.id.toUInt() }) put(tag, bits(grantee), grantee.id)
        }

        val groups = entries.keys.filterIsInstance<Grantee.Group>()
        val users = entries.keys.filterIsInstance<Grantee.User>()
        put(OWNER, bits(Grantee.Owner))
        putNamed(USER, users)
        put(OWNING_GROUP, bits(Grantee.OwningGroup))
        putNamed(GROUP, groups)
        // Required if anyone is named, and then it limits all of these.
        if (!isMinimal) put(MASK, (users + groups + Grantee.OwningGroup).fold(0) { all, one -> all or bits(one) })
        put(OTHERS, bits(Grantee.Others))
        return buffer.array().copyOf(buffer.position())
    }

    companion object {
        private val Access.bit: Int get() = if (this == Access.Read) READ else WRITE

        /** The bits that [access] to a file needs, or for a directory. */
        fun bits(access: Access, isDirectory: Boolean): Int = access.bit + if (isDirectory) EXECUTE else 0

        /** What a file without an ACL of its own has. */
        fun ofMode(mode: Int) = PosixAcl(
            mapOf(
                Grantee.Owner to (mode shr 6 and 7),
                Grantee.OwningGroup to (mode shr 3 and 7),
                Grantee.Others to (mode and 7),
            ),
        )

        fun parse(attribute: ByteArray): PosixAcl {
            val buffer = ByteBuffer.wrap(attribute).order(ByteOrder.LITTLE_ENDIAN)
            check(buffer.getInt() == VERSION) { "Unknown kind of ACL" }
            val entries = LinkedHashMap<Grantee, Int>()
            var mask = READ or WRITE or EXECUTE
            while (buffer.hasRemaining()) {
                val tag = buffer.getShort().toInt()
                val bits = buffer.getShort().toInt()
                val id = buffer.getInt()
                val grantee = when (tag) {
                    OWNER -> Grantee.Owner
                    USER -> Grantee.User(id)
                    OWNING_GROUP -> Grantee.OwningGroup
                    GROUP -> Grantee.Group(id)
                    OTHERS -> Grantee.Others
                    else -> null.also { if (tag == MASK) mask = bits }
                }
                if (grantee != null) entries.putIfAbsent(grantee, bits) // Linux uses the first one too
            }
            return PosixAcl(
                entries.mapValues { (grantee, bits) ->
                    if (grantee == Grantee.Owner || grantee == Grantee.Others) bits else bits and mask
                },
            )
        }
    }
}
