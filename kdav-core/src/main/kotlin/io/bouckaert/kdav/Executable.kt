package io.bouckaert.kdav

import javax.xml.namespace.QName

/**
 * Whether a file is a program: `T` or `F`. This property comes from Apache's `mod_dav_fs`. The clients davfs2 and
 * cadaver use it too.
 */
internal val EXECUTABLE: QName = QName("http://apache.org/dav/props/", "executable")

/** What this makes of a file, or null if it sets something else or the value is invalid. */
internal val PropertyChange.isExecutable: Boolean?
    get() = if (name != EXECUTABLE) null else when (value?.textContent?.trim()) {
        "T" -> true
        "F" -> false
        else -> null
    }

/** What these changes make of a file, or null if it stays as it is. */
internal val List<PropertyChange>.isExecutable: Boolean? get() = mapNotNull { it.isExecutable }.lastOrNull()
