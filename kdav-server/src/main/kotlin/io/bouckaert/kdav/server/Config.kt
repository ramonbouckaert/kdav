package io.bouckaert.kdav.server

import io.bouckaert.kdav.AccessRule
import io.bouckaert.kdav.Account
import io.bouckaert.kdav.LoginMethod
import io.bouckaert.kdav.PasswordHash
import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.User
import io.bouckaert.kdav.storage.SystemUser
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.util.regex.PatternSyntaxException
import kotlin.io.path.readText

/** A problem that whoever runs kdav has to solve. */
internal class ConfigException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The content of `config.json`, which README.md describes. */
@Serializable
internal class Config(
    val root: String,
    val host: String = "127.0.0.1",
    val port: Int = 8080,
    val behindHttpsProxy: Boolean = false,
    val users: List<UserConfig> = emptyList(),
) {
    /** Empty if nobody has to log in. */
    fun accounts(): List<Account> {
        if (users.isEmpty()) {
            if (InetAddress.getByName(host).isLoopbackAddress) return emptyList()
            throw ConfigException("Without \"users\", kdav can only listen on this computer: \"host\": \"127.0.0.1\"")
        }
        if (!behindHttpsProxy && users.any { MethodName.Basic in it.authentication }) {
            throw ConfigException(
                "\"basic\" authentication sends passwords unprotected, so it needs HTTPS. If there is a proxy in " +
                    "front of kdav that accepts only HTTPS, set \"behindHttpsProxy\": true",
            )
        }
        users.groupBy { it.name }.values.find { it.size > 1 }?.let {
            throw ConfigException("There are two users called ${it.first().name}")
        }
        return users.map {
            try {
                it.account()
            } catch (e: IllegalArgumentException) {
                throw ConfigException("The user ${it.name} is not valid. ${e.message}", e)
            }
        }
    }

    companion object {
        fun read(file: Path): Config {
            val config = try {
                Json.decodeFromString<Config>(file.readText())
            } catch (e: IOException) {
                throw ConfigException("Cannot read $file. See README.md for what it should contain", e)
            } catch (e: SerializationException) {
                // The other lines repeat parts of the file, which can include passwords.
                throw ConfigException("$file is not valid: ${e.message?.lineSequence()?.first()}", e)
            }
            if (config.users.isNotEmpty() && Files.getPosixFilePermissions(file).any { it in public }) {
                throw ConfigException("Other users can access the passwords in $file. Run: chmod o= $file")
            }
            val root = runCatching { Path.of(config.root).toRealPath() }
                .getOrElse { throw ConfigException("Cannot open the \"root\" directory ${config.root}", it) }
            if (file.toRealPath().startsWith(root)) {
                throw ConfigException("$file must not be inside $root, where users could get at it")
            }
            if (config.port !in 0..65535) throw ConfigException("There is no \"port\" ${config.port}")
            try {
                InetAddress.getByName(config.host)
            } catch (e: UnknownHostException) {
                throw ConfigException("Cannot find the \"host\" ${config.host}", e)
            }
            return config
        }

        private val public = setOf(
            PosixFilePermission.OTHERS_READ,
            PosixFilePermission.OTHERS_WRITE,
            PosixFilePermission.OTHERS_EXECUTE,
        )
    }
}

@Serializable
internal class UserConfig(
    val name: String,
    val linuxUser: String,
    val password: PasswordConfig,
    val authentication: Set<MethodName> = setOf(MethodName.Digest),
    /** Null if the user may do everything that their Linux user can. */
    val allow: List<RuleConfig>? = null,
    /** A regular expression for the programs that are offered only the [authentication] of this user. */
    val userAgent: String? = null,
) {
    fun account(): Account {
        require(authentication.isNotEmpty()) { "\"authentication\" is empty" }
        val user = User(name, SystemUser.find(linuxUser), allow?.map { it.rule() })
        val methods = authentication.mapTo(mutableSetOf()) { it.method }
        val programs = userAgent?.let { parseRegex("userAgent", it) }
        return Account(user, PasswordHash(password.sha256, password.md5), methods, programs)
    }
}

/** Allows [actions] at the [paths] that this regular expression matches, or if it is null, at all of them. */
@Serializable
internal class RuleConfig(val actions: Set<ActionName>, val paths: String? = null) {
    fun rule(): AccessRule {
        require(actions.isNotEmpty()) { "\"actions\" is empty" }
        return AccessRule(actions.flatMapTo(mutableSetOf()) { it.privileges }, paths?.let { pathPattern(it) })
    }

    private fun pathPattern(text: String): Regex {
        val pattern = parseRegex("paths", text, RegexOption.DOT_MATCHES_ALL) // names can have line breaks in them
        // If it does not match this, nor could with more after it, it would allow nothing at all.
        val isPossible = pattern.toPattern().matcher("/").run { matches() || hitEnd() }
        require(isPossible) { "\"paths\" matches nothing, because every path starts with a slash" }
        return pattern
    }
}

private fun parseRegex(setting: String, text: String, vararg options: RegexOption): Regex = try {
    Regex(text, options.toSet())
} catch (e: PatternSyntaxException) {
    throw IllegalArgumentException("\"$setting\" is not a regular expression: ${e.description}", e)
}

@Serializable
internal class PasswordConfig(
    @SerialName("SHA-256") val sha256: String,
    @SerialName("MD5") val md5: String? = null,
)

@Serializable
internal enum class MethodName(val method: LoginMethod) {
    @SerialName("digest")
    Digest(LoginMethod.Digest),

    @SerialName("basic")
    Basic(LoginMethod.Basic),
}

/** The names that RFC 3744 section 3 gives them, and two for the parts of `read`, which has none there. */
@Serializable
internal enum class ActionName(vararg privileges: Privilege) {
    @SerialName("read")
    Read(Privilege.ReadContent, Privilege.ReadProperties),

    @SerialName("read-content")
    ReadContent(Privilege.ReadContent),

    @SerialName("list")
    ListAndDescribe(Privilege.ReadProperties),

    /** Not to give others access, which is not a part of this in the RFC either. */
    @SerialName("write")
    Write(Privilege.WriteContent, Privilege.WriteProperties, Privilege.Bind, Privilege.Unbind),

    @SerialName("write-content")
    WriteContent(Privilege.WriteContent),

    @SerialName("write-properties")
    WriteProperties(Privilege.WriteProperties),

    @SerialName("bind")
    Bind(Privilege.Bind),

    @SerialName("unbind")
    Unbind(Privilege.Unbind),

    @SerialName("write-acl")
    WriteAcl(Privilege.WriteAcl),
    ;

    val privileges = privileges.toList()
}
