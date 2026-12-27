package io.bouckaert.kdav.fuse.client

/** How many bytes there is room for, and how many are used. */
internal class Quota(val available: Long, val used: Long)
