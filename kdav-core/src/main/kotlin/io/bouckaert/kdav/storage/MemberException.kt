package io.bouckaert.kdav.storage

/** A [member] of a collection stopped something that had to be done to all of it or not at all. */
public class MemberException(public val member: ResourceFailure) : StoreException(member.cause.reason, member.cause)
