package io.bouckaert.kdav.fuse.client

/**
 * Gets what a server says about folders while it arrives, in the order of these functions. They are all called by the
 * thread that has asked.
 */
internal interface ListsReceiver {
    /** There is a folder at [path], in which the one that was asked for is. The [quota] is null if nobody knows it. */
    fun ancestor(path: String, attributes: Attributes, quota: Quota?)

    /** This is in the folder that was asked for. That itself has an empty name. */
    fun found(name: String, attributes: Attributes)

    /** That was all of this folder, but the server can still send others. */
    fun end()

    /** What is in another folder at [path], which is always complete. That itself has an empty name here too. */
    fun list(path: String, content: List<Pair<String, Attributes>>)
}
