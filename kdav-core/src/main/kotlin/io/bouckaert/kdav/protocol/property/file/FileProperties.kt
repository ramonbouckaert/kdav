package io.bouckaert.kdav.protocol.property.file

import io.bouckaert.kdav.protocol.property.MODIFIED
import io.bouckaert.kdav.xml.dav
import javax.xml.namespace.QName

/**
 * Sets the same time as [OC_MTIME] later. Clients of ownCloud and Nextcloud use this, but no property can be read by
 * this name.
 */
internal val LAST_MODIFIED: QName = dav("lastmodified")

/** Windows sets this when it copies a file. */
internal val WINDOWS_LAST_MODIFIED = QName("urn:schemas-microsoft-com:", "Win32LastModifiedTime")

/**
 * Whether a file is a program: `T` or `F`. This property comes from Apache's `mod_dav_fs`. The clients davfs2 and
 * cadaver use it too.
 */
internal val EXECUTABLE: QName = QName("http://apache.org/dav/props/", "executable")

/** The ones that are not stored as properties, because they change the file itself. */
internal val propertiesOfFile = setOf(LAST_MODIFIED, MODIFIED, EXECUTABLE)
