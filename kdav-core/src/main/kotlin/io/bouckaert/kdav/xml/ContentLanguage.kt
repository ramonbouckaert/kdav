package io.bouckaert.kdav.xml

/** The property for the language of a file's content, which is also sent as a Content-Language header. */
internal val CONTENT_LANGUAGE = dav("getcontentlanguage")

// Possessive, because Java would otherwise need a deep stack for a long list.
private const val LANGUAGE_TAG = "[A-Za-z]{1,8}(?:-[A-Za-z0-9]{1,8})*+"
private val languageTags = Regex("$LANGUAGE_TAG(?:[ \t]*,[ \t]*$LANGUAGE_TAG)*+")

/** Whether [value] is valid, and so also safe to send, as a Content-Language header. */
internal fun isContentLanguage(value: String): Boolean = languageTags.matches(value)
