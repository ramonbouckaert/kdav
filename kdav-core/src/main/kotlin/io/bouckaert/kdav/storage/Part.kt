package io.bouckaert.kdav.storage

/** The next [items] of a list that comes in parts. */
public class Part<out T>(
    public val items: List<T>,
    /** Whether there are no more. Otherwise, it can take a while to find out what comes next, which can be nothing. */
    public val isLast: Boolean,
)
