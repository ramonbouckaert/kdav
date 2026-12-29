package io.bouckaert.kdav.fuse.file

/**
 * What the server was asked before anybody wanted to know it, by the paths that it is about. This is not a cache: each
 * [Question] is used once, and only for as long as it [isCurrent]. No more than [max] wait at the same time. Whoever
 * has these makes sure that only one thread uses them at a time.
 */
internal class EarlyQuestions<Question : Any>(
    private val max: Int = Int.MAX_VALUE,
    private val isCurrent: (Question) -> Boolean,
) {
    private val questions = HashMap<String, Question>()

    /** Asks about [path], unless that has been done or there are too many. */
    fun ask(path: String, ask: () -> Question) {
        if (path !in questions && questions.size < max) questions[path] = ask()
    }

    /** The question about [path] if there is one, which is then used, even if it is too old. */
    fun take(path: String): Question? = questions.remove(path)

    /** Forgets what is too old to be used, and with that makes room for others. */
    fun forgetOld() {
        questions.values.removeIf { !isCurrent(it) }
    }

    /** Forgets what is about paths for which [isChanged] is true. */
    fun forget(isChanged: (path: String) -> Boolean) {
        questions.keys.removeIf(isChanged)
    }
}
