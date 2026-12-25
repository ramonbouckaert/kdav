package io.bouckaert.kdav.xml

import javax.xml.namespace.QName

internal const val DAV_NAMESPACE = "DAV:"

internal fun dav(name: String) = QName(DAV_NAMESPACE, name)
