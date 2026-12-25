package io.bouckaert.kdav.storage

/**
 * The resource at [path] is locked. Without [isConflict], the request needed a token for [lock] or for another lock
 * on the same resource. With it, [lock] rules out another one that would have covered the resource too.
 */
public class LockedException(
    public val lock: Lock,
    public val path: ResourcePath,
    public val isConflict: Boolean,
) : StoreException(Reason.Locked)
