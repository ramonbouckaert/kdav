package io.bouckaert.kdav.storage.engine.part

import io.bouckaert.kdav.storage.Lock
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.metadata.Metadata

/** Describes files and directories as the resources that clients see. */
internal interface ResourceDescriber {
    fun describe(entry: Entry): Resource

    /** The same if what is [recorded] about [entry] has been read already. */
    fun describe(entry: Entry, recorded: Metadata): Resource

    /** The same for a member of a collection, if the locks that it has [inherited] from there are known already. */
    fun describeMember(member: Entry, inherited: List<Lock>): Resource
}
