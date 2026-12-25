package io.bouckaert.kdav.protocol.property.update

import org.w3c.dom.Element
import javax.xml.namespace.QName

/** One property in a PROPPATCH. A null [value] removes it. */
internal class PropertyChange(val name: QName, val value: Element?)
