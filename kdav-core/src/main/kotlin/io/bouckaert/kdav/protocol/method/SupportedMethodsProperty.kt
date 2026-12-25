package io.bouckaert.kdav.protocol.method

import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.protocol.property.StructuredProperty
import io.bouckaert.kdav.xml.dav

/** RFC 3253 section 3.1.3. */
internal val supportedMethods = StructuredProperty<Described>(dav("supported-method-set")) {
    { for (method in SupportedMethods.of(it)) element(dav("supported-method"), mapOf("name" to method.value)) }
}
