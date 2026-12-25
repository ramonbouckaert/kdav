package io.bouckaert.kdav.storage

/** A resource that stopped part of an operation. */
public class ResourceFailure(
    public val path: ResourcePath,
    public val isCollection: Boolean,
    public val cause: StoreException,
)
