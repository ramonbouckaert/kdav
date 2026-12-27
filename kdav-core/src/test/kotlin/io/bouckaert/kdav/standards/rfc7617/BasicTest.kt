package io.bouckaert.kdav.standards.rfc7617

import io.bouckaert.kdav.Account
import io.bouckaert.kdav.Authentication
import io.bouckaert.kdav.LoginMethod
import io.bouckaert.kdav.PasswordHash
import io.bouckaert.kdav.User
import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.webDavTest
import java.util.Base64
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/**
 * Basic, the way to log in that sends the password as it is (RFC 7617). All connections of the server in these tests
 * are secure, because otherwise kdav does not offer or accept it. That is what RFC 4918 demands, and tested there.
 */
class BasicTest {
    /** Runs [test] on a server where [name] can log in with this [password]. */
    private fun test(name: String, password: String, test: suspend WebDavTestScope.() -> Unit) {
        val account = Account(User(name), PasswordHash.of(name, password), setOf(LoginMethod.Basic))
        webDavTest(authentication = Authentication(listOf(account), isSecure = true), test = test)
    }

    private suspend fun WebDavTestScope.login(authorization: String): Int =
        status("PROPFIND", "/", "Authorization" to authorization)

    private fun encode(credentials: String) = Base64.getEncoder().encodeToString(credentials.toByteArray())

    /**
     * [Section 2](https://www.rfc-editor.org/rfc/rfc7617.html#section-2):
     *
     * > If the user agent wishes to send the user-id "Aladdin" and password "open sesame", it would use the following
     * > header field:
     * >
     * > Authorization: Basic QWxhZGRpbjpvcGVuIHNlc2FtZQ==
     *
     * [Section 2](https://www.rfc-editor.org/rfc/rfc7617.html#section-2):
     *
     * > Note that both scheme and parameter names are matched case-insensitively.
     */
    @Test
    fun `2 the example of the RFC works`() = test("Aladdin", "open sesame") {
        for (scheme in listOf("Basic", "basic", "BASIC")) {
            assertEquals(207, login("$scheme QWxhZGRpbjpvcGVuIHNlc2FtZQ=="), scheme)
        }
    }

    /**
     * [Section 2](https://www.rfc-editor.org/rfc/rfc7617.html#section-2):
     *
     * > The server will service the request only if it can validate the user-id and password for the protection space
     * > applying to the requested resource.
     *
     * These have the wrong password, or a part of the right one, or another user; the others have no password at all,
     * or are not even Base64.
     */
    @Test
    fun `2 anything else is refused`() = test("Aladdin", "open sesame") {
        for (wrong in listOf("Aladdin:sesame", "Aladdin:open", "Aladdin:", "Jafar:open sesame", ":", "Aladdin", "")) {
            assertEquals(401, login("Basic ${encode(wrong)}"), wrong)
        }
        for (header in listOf("Basic", "Basic !", "Basic Aladdin:open sesame")) assertEquals(401, login(header), header)
    }

    /**
     * [Section 2](https://www.rfc-editor.org/rfc/rfc7617.html#section-2):
     *
     * > the first colon in a user-pass string separates user-id and password from one another; text after the first
     * > colon is part of the password.
     */
    @Test
    fun `2 a password can have colons`() = test("a", "x:y:") {
        assertEquals(207, login("Basic ${encode("a:x:y:")}"))
        assertEquals(401, login("Basic ${encode("a:x")}"))
    }

    /**
     * [Section 2](https://www.rfc-editor.org/rfc/rfc7617.html#section-2):
     *
     * > The authentication parameter 'realm' is REQUIRED
     *
     * [Section 2.1](https://www.rfc-editor.org/rfc/rfc7617.html#section-2.1):
     *
     * > The only allowed value is "UTF-8" ... It indicates that the server expects character data to be converted to
     * > Unicode Normalization Form C ("NFC"; see Section 3 of \[RFC5198\]) and to be encoded into octets using the
     * > UTF-8 character encoding scheme
     *
     * Without the `charset`, some browsers send letters outside ASCII in the encoding of the computer that they run on.
     */
    @Test
    fun `2 and 2_1 the challenge says how to encode the password`() = test("a", "x") {
        val offers = send("GET", "/").headers.getAll("WWW-Authenticate")!!
        assertContains(offers.single(), Regex("^Basic .*realm=\"[^\"]+\""))
        assertContains(offers.single(), "charset=\"UTF-8\"")
    }

    /**
     * [Section 2.1](https://www.rfc-editor.org/rfc/rfc7617.html#section-2.1):
     *
     * > The user's name is "test", and the password is the string "123" followed by the Unicode character U+00A3 (POUND
     * > SIGN). ... Thus, the Authorization header field would be:
     * >
     * > Authorization: Basic dGVzdDoxMjPCow==
     */
    @Test
    fun `2_1 the example with a pound sign works`() = test("test", "123\u00a3") {
        assertEquals(207, login("Basic dGVzdDoxMjPCow=="))
    }

    /**
     * [Section 2.1](https://www.rfc-editor.org/rfc/rfc7617.html#section-2.1):
     *
     * > For the user-id, recipients MUST support all characters defined in the "UsernameCasePreserved" profile defined
     * > in Section 3.3 of \[RFC7613\], with the exception of the colon (":") character.
     */
    @Ignore(
        "Names of accounts can only have the letters, digits and signs of ASCII that Linux allows for its users and " +
            "that e-mail addresses usually have. The administrator chooses them and gets an error for any other. An " +
            "account can use both Basic and Digest, and for Digest clients encode other letters in different ways or " +
            "not at all. Passwords have no such limit.",
    )
    @Test
    fun `2_1 a name can have any letters`() = test("J\u00e4s\u00f8n", "x") {
        assertEquals(207, login("Basic ${encode("J\u00e4s\u00f8n:x")}"))
    }
}
