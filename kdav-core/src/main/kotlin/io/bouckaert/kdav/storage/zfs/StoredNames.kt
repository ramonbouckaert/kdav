package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.storage.SystemUser
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.Path
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap

/**
 * What a dataset takes for the same name: the [form] of Unicode in which it compares them, if any, and whether it
 * [ignoresCase].
 */
internal class NameRules(private val form: Normalizer.Form?, private val ignoresCase: Boolean) {
    /** Whether something that is stored with another name could be found by this [name]. */
    fun canDiffer(name: String): Boolean = when {
        ignoresCase || form == Normalizer.Form.NFKC || form == Normalizer.Form.NFKD -> true
        form == null -> false
        else -> name.any { it.code >= 128 || it in LOOKALIKES }
    }

    /** The same for all names that are the same to the dataset. */
    fun key(name: String): String {
        val normal = normalize(name)
        return if (ignoresCase) normalize(upperCase(normal)) else normal
    }

    private fun normalize(name: String) = if (form == null) name else Normalizer.normalize(name, form)

    /** One character at a time, as ZFS does it: `ß` does not become `SS`. */
    private fun upperCase(name: String) = buildString {
        name.codePoints().forEach { appendCodePoint(Character.toUpperCase(it)) }
    }

    companion object {
        /** The only ASCII characters that Unicode has twice. The other `K` is the sign for kelvin. */
        const val LOOKALIKES = "K;`"
    }
}

/**
 * Finds names as they are stored. If a dataset has `normalization` or `casesensitivity=insensitive`, a file can be
 * found by other names too, but it would be wrong to use those. Locks and moves compare paths, and Linux remembers each
 * name separately: it can still find a file by one after it was deleted by another.
 */
internal class StoredNames {
    /** By device number. Nothing can change the rules of a dataset after it was created. */
    private val rules = ConcurrentHashMap<Long, NameRules>()

    /** Returns a function that gives a name in [directory] as it is stored, or as it is if there is no such name. */
    fun of(directory: Entry): (String) -> String {
        val rules = rules.computeIfAbsent(directory.device) { rulesAt(directory.path) }
        val stored by lazy { list(directory.path) }
        val byKey by lazy { stored.associateBy { rules.key(it) } }
        return { name -> if (!rules.canDiffer(name) || name in stored) name else byKey[rules.key(name)] ?: name }
    }

    /** Runs as the server, because a user can have permission to use a directory but not to list it. */
    private fun list(directory: Path): Set<String> = try {
        ThreadUser.run(SystemUser.process) {
            Files.newDirectoryStream(directory).use { found -> found.mapTo(HashSet()) { it.fileName.toString() } }
        }
    } catch (_: AccessDeniedException) {
        emptySet()
    }

    private fun rulesAt(directory: Path): NameRules = ThreadUser.run(SystemUser.process) {
        val store = Files.getFileStore(directory)
        if (store.type() != "zfs") return@run NameRules(null, false)
        val form = try {
            forms[zfs("get", "-H", "-o", "value", "normalization", store.name()).trim()]
        } catch (e: IOException) {
            // The worst that can happen is that kdav does not let two such names be used side by side.
            logger.info("Taking both ways to write an accent for the same on {}: {}", store.name(), e.message)
            Normalizer.Form.NFD
        }
        NameRules(form, Mount.all().any { it.source == store.name() && "caseinsensitive" in it.options })
    }

    private companion object {
        val logger = LoggerFactory.getLogger(StoredNames::class.java)!!

        val forms = mapOf(
            "formC" to Normalizer.Form.NFC,
            "formD" to Normalizer.Form.NFD,
            "formKC" to Normalizer.Form.NFKC,
            "formKD" to Normalizer.Form.NFKD,
        )
    }
}
