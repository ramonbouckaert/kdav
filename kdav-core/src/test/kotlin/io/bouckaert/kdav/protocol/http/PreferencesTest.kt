package io.bouckaert.kdav.protocol.http

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PreferencesTest {
    @Test
    fun `what is quoted is not a preference`() {
        assertTrue(Preferences("foo=\"a, b\", Return = \"minimal\"; bar").isMinimal)
        assertFalse(Preferences("foo=\"a, return=minimal\"").isMinimal)
        assertFalse(Preferences("foo=\"a\\\", return=minimal\"").isMinimal) // the first of these quotes is escaped
        assertTrue(Preferences("foo=a\\, return=minimal").isMinimal) // but only a quoted string has escapes
    }

    @Test
    fun `the first of several counts`() {
        val preferences = Preferences("return=representation, return=minimal, depth-noroot")
        assertTrue(preferences.wantsRepresentation && preferences.excludesRoot)
        assertFalse(preferences.isMinimal)
    }
}
