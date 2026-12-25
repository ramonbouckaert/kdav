package io.bouckaert.kdav.protocol.listing

import io.bouckaert.kdav.protocol.resource.hasContent
import io.bouckaert.kdav.protocol.resource.pastModified
import io.bouckaert.kdav.storage.Member

/** What a user may know about a member. If it is not [isReadable], that is only its URL. */
internal class ListingRow(member: Member, isReadable: Boolean) {
    val name = member.name
    val isCollection = member.resource.isCollection
    val size = member.resource.length.takeIf { isReadable && member.resource.hasContent }
    val modified = member.resource.pastModified.takeIf { isReadable }
}
