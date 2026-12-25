package io.bouckaert.kdav.storage

/** Storage in bytes, shared by everything under the same limit. */
public class Quota(public val available: Long, public val used: Long)
