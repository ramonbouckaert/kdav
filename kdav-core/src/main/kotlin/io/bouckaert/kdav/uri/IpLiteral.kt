package io.bouckaert.kdav.uri

private val laterVersion = Regex("""[vV][0-9A-Fa-f]++\.[\w.~!$&'()*+,;=:-]++""")

/** Only some clients on a link-local address send this, although it means nothing to a server (RFC 6874). */
private val zone = Regex("""%25[\w.~%-]++""")
private val group = Regex("[0-9A-Fa-f]{1,4}")
private const val BYTE = """(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)"""
private val ipv4 = Regex("""$BYTE(?:\.$BYTE){3}""")

/** Whether [text] can be between the brackets of a URI's host (RFC 3986 section 3.2.2). */
internal fun isIpLiteral(text: String): Boolean {
    if (laterVersion.matches(text)) return true
    val address = text.substringBefore("%25")
    return isIpv6(address) && (address == text || zone.matches(text.drop(address.length)))
}

private fun isIpv6(address: String): Boolean {
    // Where there is a double colon, it stands for one or more groups of zeros.
    val sides = address.split("::")
    val groups = sides.flatMap { if (it.isEmpty()) emptyList() else it.split(':') }
    // The last two groups can be written as an IPv4 address.
    val endsWithIpv4 = sides.last().isNotEmpty() && ipv4.matches(groups.last())
    val count = groups.size + if (endsWithIpv4) 1 else 0
    val isComplete = if (sides.size == 1) count == 8 else sides.size == 2 && count < 8
    return isComplete && groups.dropLast(if (endsWithIpv4) 1 else 0).all { group.matches(it) }
}
