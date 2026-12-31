package io.bouckaert.kdav

/** A [user] and how they can log in. */
public class Account(
    public val user: User,
    public val password: PasswordHash,
    public val methods: Set<LoginMethod> = setOf(LoginMethod.Digest),
    /**
     * The only programs that this user can log in with: those with a `User-Agent` header that this matches as a whole.
     * If it is null, that is any program. Those that match are offered only the [methods] of this user, and not those
     * of others, because some programs give up if the first offer is one that they do not know.
     *
     * Any program can send any `User-Agent`, so this does not replace a good password.
     */
    public val userAgent: Regex? = null,
) {
    init {
        // Both methods put the name in a header, where other characters would need encoding.
        require(Regex("[A-Za-z0-9._@-]+").matches(user.name)) {
            "The user name \"${user.name}\" can only contain letters, digits and . _ @ -"
        }
    }

    /** Whether the user can log in with a program that has this `User-Agent`, or null if it does not send one. */
    internal fun allowsProgram(name: String?): Boolean {
        if (userAgent == null) return true
        // Anybody can send this, and an expression can take very long for a text that is made for that.
        return name != null && userAgent.matches(name.take(MAX_USER_AGENT))
    }

    private companion object {
        /** How many characters of a `User-Agent` count. */
        const val MAX_USER_AGENT = 1000
    }
}
