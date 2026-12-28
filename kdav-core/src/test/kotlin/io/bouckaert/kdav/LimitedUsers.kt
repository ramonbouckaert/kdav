package io.bouckaert.kdav

/** A user who may do everything but what is [denied]. */
fun userWithout(name: String, denied: Set<Privilege>) = User(name, allowed = listOf(AccessRule(everything - denied)))

/** A user who may do everything, but only at the paths that this matches. */
fun userAt(name: String, paths: String) = User(name, allowed = listOf(AccessRule(everything, Regex(paths))))

private val everything = Privilege.entries.toSet()
