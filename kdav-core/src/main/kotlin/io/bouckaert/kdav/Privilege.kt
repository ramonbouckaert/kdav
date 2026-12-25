package io.bouckaert.kdav

/**
 * Kinds of access, from RFC 3744 section 3. Its `DAV:write` is [WriteContent], [WriteProperties], [Bind] and [Unbind].
 * [WriteAcl] is to change permissions.
 */
public enum class Privilege(internal val label: String) {
    Read("read"),
    WriteContent("write-content"),
    WriteProperties("write-properties"),
    Bind("bind"),
    Unbind("unbind"),
    WriteAcl("write-acl"),
}
