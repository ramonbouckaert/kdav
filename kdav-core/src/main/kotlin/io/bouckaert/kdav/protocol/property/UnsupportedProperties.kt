package io.bouckaert.kdav.protocol.property

import io.bouckaert.kdav.xml.dav
import javax.xml.namespace.QName

/** The condition that is not met for one of the [unsupportedProperties]. */
internal const val UNSUPPORTED_PROPERTY = "supported-live-property"

/** The properties that RFC 3253 defines for features that kdav does not have. */
internal val unsupportedProperties: Set<QName> = setOf(
    "comment", "creator-displayname", // section 3
    "checkout-fork", "checkin-fork", // sections 4 and 9
    "version-set", "root-version", "version-history", // section 5
    "workspace-checkout-set", "workspace", // section 6
    "label-name-set", // section 8
    "auto-update", // section 9
    "merge-set", "auto-merge-set", // section 11
    "baseline-controlled-collection", "subbaseline-set", "baseline-collection", // section 12
    "version-controlled-configuration", "baseline-controlled-collection-set",
    "activity-version-set", "activity-checkout-set", "subactivity-set", "current-workspace-set", // section 13
    "activity-set", "unreserved", "current-activity-set",
    "eclipsed-set", "version-controlled-binding-set", // section 14
).mapTo(mutableSetOf()) { dav(it) }
