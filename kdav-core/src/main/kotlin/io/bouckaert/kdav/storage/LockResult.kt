package io.bouckaert.kdav.storage

/** A new lock. [created] is true if there was nothing at the URL, so an empty file was created there. */
public class LockResult(public val created: Boolean, public val lock: Lock, public val resource: Resource)
