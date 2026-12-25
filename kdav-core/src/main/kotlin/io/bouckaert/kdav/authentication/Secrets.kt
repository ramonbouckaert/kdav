package io.bouckaert.kdav.authentication

import java.security.MessageDigest

/** Compares two secrets, which takes the same time wherever the difference is. */
internal fun isSameSecret(a: String, b: String): Boolean = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
