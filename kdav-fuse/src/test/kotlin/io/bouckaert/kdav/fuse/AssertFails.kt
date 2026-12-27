package io.bouckaert.kdav.fuse

import io.bouckaert.kdav.fuse.file.Failure
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Makes sure that [action] fails, and that a program then hears of this [failure]. */
internal fun assertFails(failure: Failure, action: () -> Unit) =
    assertEquals(failure, Failure.of(assertFailsWith<Exception> { action() }))
