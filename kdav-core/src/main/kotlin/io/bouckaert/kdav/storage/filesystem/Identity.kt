package io.bouckaert.kdav.storage.filesystem

/** Whose file permissions count. They belong to a thread, so nothing that runs here can suspend or move to another. */
internal interface Identity {
    /** Runs [block] with the user's own file permissions. */
    fun <T> asUser(block: () -> T): T

    /** Runs [block] with the file permissions of the server instead. */
    fun <T> asServer(block: () -> T): T

    /** Runs [block] with the file permissions of whoever owns [entry], or of the server if it may not act as them. */
    fun <T> asOwnerOf(entry: Entry, block: () -> T): T
}
