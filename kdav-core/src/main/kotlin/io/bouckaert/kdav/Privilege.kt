package io.bouckaert.kdav

/**
 * Kinds of access, from RFC 3744 section 3. Its `DAV:write` is [WriteContent], [WriteProperties], [Bind] and [Unbind].
 * [WriteAcl] is to change permissions.
 *
 * Its `DAV:read` is [ReadContent] and [ReadProperties]. The RFC has no names for these, so that is what clients hear
 * about if they lack one of them.
 */
public enum class Privilege(internal val label: String) {
    /** To open a file. This means nothing for a collection. */
    ReadContent("read"),

    /** To list a collection, and to see everything about a file but its content. */
    ReadProperties("read"),
    WriteContent("write-content"),
    WriteProperties("write-properties"),
    Bind("bind"),
    Unbind("unbind"),
    WriteAcl("write-acl"),
}
