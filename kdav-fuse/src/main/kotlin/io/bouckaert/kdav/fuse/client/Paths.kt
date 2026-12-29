package io.bouckaert.kdav.fuse.client

/** The path of the folder that has what is at [path]. */
internal fun folderOf(path: String): String = path.substringBeforeLast('/').ifEmpty { "/" }

/** The name of what is at [path], in the folder that has it. */
internal fun nameOf(path: String): String = path.substringAfterLast('/')

/** The path of what has this [name] in the [folder]. */
internal fun pathIn(folder: String, name: String): String = folder.trimEnd('/') + "/" + name

/** Whether this path is [folder] or anything in it. */
internal fun String.isIn(folder: String): Boolean = this == folder || startsWith(pathIn(folder, ""))
