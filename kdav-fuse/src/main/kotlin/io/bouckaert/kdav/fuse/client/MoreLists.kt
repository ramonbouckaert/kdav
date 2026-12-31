package io.bouckaert.kdav.fuse.client

/** Which lists a server should send after that of the folder that it is asked for, if they are not too long. */
internal class MoreLists(
    /** The paths of other folders, in the order in which they are needed. */
    val folders: List<String>,
    /** Whether the lists of all folders in them are needed too, and of those in the first one. */
    val isDeep: Boolean,
    /** How many files, folders and links there can be in all of these lists together. */
    val maxFiles: Int,
)
