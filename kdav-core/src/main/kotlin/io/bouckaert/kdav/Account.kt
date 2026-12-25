package io.bouckaert.kdav

/** A [user] and how they can log in. */
public class Account(
    public val user: User,
    public val password: PasswordHash,
    public val methods: Set<LoginMethod> = setOf(LoginMethod.Digest),
) {
    init {
        // Both methods put the name in a header, where other characters would need encoding.
        require(Regex("[A-Za-z0-9._@-]+").matches(user.name)) {
            "The user name \"${user.name}\" can only contain letters, digits and . _ @ -"
        }
    }
}
