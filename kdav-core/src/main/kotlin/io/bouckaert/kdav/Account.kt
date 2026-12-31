package io.bouckaert.kdav

/** A [user] and how they can log in. */
public class Account(
    public val user: User,
    public val password: PasswordHash,
    public val methods: Set<LoginMethod> = setOf(LoginMethod.Digest),
    /**
     * The programs that only this user logs in with: those with a `User-Agent` header that this matches as a whole.
     * They are offered only the [methods] of this user, and not those of others, because some programs give up if the
     * first offer is one that they do not know. This has no influence on who can log in, or how.
     */
    public val userAgent: Regex? = null,
) {
    init {
        // Both methods put the name in a header, where other characters would need encoding.
        require(Regex("[A-Za-z0-9._@-]+").matches(user.name)) {
            "The user name \"${user.name}\" can only contain letters, digits and . _ @ -"
        }
    }
}
