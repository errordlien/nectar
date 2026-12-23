package app.nectar.translation

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A message's translation. [source] is the text it's of, so an edit makes it out of date. */
sealed interface MessageTranslation {
    val source: String

    data class Working(override val source: String) : MessageTranslation
    data class Done(
        override val source: String,
        val text: String,
        val from: String,
        val to: String,
        /** Made by the chat's auto-translate rather than asked for. */
        val automatic: Boolean,
    ) : MessageTranslation
}

/** Something to ask before a message can be translated. */
sealed interface TranslationQuestion {
    val key: String
    val text: String

    /** [languages] have to be fetched first. */
    data class Download(override val key: String, override val text: String, val from: String, val languages: Set<String>) : TranslationQuestion

    /** Which language is it in? [detected] is what it looked like, if anything. */
    data class Language(override val key: String, override val text: String, val detected: String?) : TranslationQuestion
}

/**
 * The open chat's translations, by event id. In memory only, like the
 * decrypted messages they're made from, and dropped with the chat.
 */
class ChatTranslations(
    scope: CoroutineScope,
    /** The language to translate to, at the moment. */
    private val target: () -> String,
    /** Whether this person has written Japanese in the chat, for short messages that could be Chinese. */
    private val writesJapanese: (senderId: String) -> Boolean,
    private val onError: (String, Throwable) -> Unit,
) {
    private val job = SupervisorJob(scope.coroutineContext[Job])
    private val scope = CoroutineScope(scope.coroutineContext + job)

    private val _shown = MutableStateFlow<Map<String, MessageTranslation>>(emptyMap())
    val shown: StateFlow<Map<String, MessageTranslation>> = _shown.asStateFlow()

    private val _question = MutableStateFlow<TranslationQuestion?>(null)
    val question: StateFlow<TranslationQuestion?> = _question.asStateFlow()

    private val _wanted = MutableStateFlow<Set<String>>(emptySet())

    /** Languages auto-translate came across that aren't on the phone yet. */
    val wanted: StateFlow<Set<String>> = _wanted.asStateFlow()

    /** The languages of the messages [wanted] is for. */
    private val wantedFor = HashSet<String>()

    /** Message languages the user said no to downloading for, for as long as this chat is open. */
    private val declined = HashSet<String>()

    /** Texts auto-translate is done with, by key: not foreign, hidden again, or being worked on. */
    private val settled = HashMap<String, String>()

    /** Translates a message that came on screen in an auto-translated chat. */
    fun auto(key: String, text: String, senderId: String) {
        if (settled[key] == text || _shown.value[key]?.source == text) return
        settled[key] = text
        scope.launch {
            val to = target()
            try {
                val from = MessageTranslator.identify(text, AUTO_CONFIDENCE) { writesJapanese(senderId) }
                if (from == null || from == to) return@launch
                val missing = MessageTranslator.missing(from, to)
                // Turned off, or edited, in the meantime.
                if (settled[key] != text) return@launch
                if (missing.isNotEmpty()) {
                    // Looked at again once they're here.
                    settled.remove(key)
                    if (from !in declined) {
                        wantedFor += from
                        _wanted.update { it + missing }
                    }
                    return@launch
                }
                val translated = MessageTranslator.translate(text, from, to)
                // Asked for by hand, or hidden, in the meantime: leave that be.
                if (settled[key] != text || _shown.value[key]?.source == text) return@launch
                if (translated.trim() == text.trim()) return@launch
                _shown.update { it + (key to MessageTranslation.Done(text, translated, from, to, automatic = true)) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Nobody asked for this one, so don't complain; "Translate" says
                // what's wrong. It gets another go when it's next on screen.
                if (settled[key] == text) settled.remove(key)
            }
        }
    }

    /** "Translate" on a message. */
    fun translate(key: String, text: String, senderId: String) = translate(key, text) {
        MessageTranslator.identify(text, ASKED_CONFIDENCE) { writesJapanese(senderId) }
    }

    /** The answer to a [TranslationQuestion.Language]. */
    fun translateFrom(question: TranslationQuestion.Language, language: String) = translate(question.key, question.text) { language }

    private fun translate(key: String, text: String, from: suspend () -> String?) {
        _question.value = null
        scope.launch {
            val to = target()
            val before = _shown.value[key]
            try {
                val language = from()
                if (language == null || language == to) {
                    _question.value = TranslationQuestion.Language(key, text, language)
                    return@launch
                }
                val missing = MessageTranslator.missing(language, to)
                if (missing.isNotEmpty()) {
                    _question.value = TranslationQuestion.Download(key, text, language, missing)
                    return@launch
                }
                _shown.update { it + (key to MessageTranslation.Working(text)) }
                run(key, text, language, to)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                restore(key, text, before)
                onError("Couldn't translate", e)
            }
        }
    }

    /** Yes to a [TranslationQuestion.Download]. */
    fun download(question: TranslationQuestion.Download) {
        _question.value = null
        val before = _shown.value[question.key]
        _shown.update { it + (question.key to MessageTranslation.Working(question.text)) }
        scope.launch {
            try {
                MessageTranslator.download(question.languages)
                run(question.key, question.text, question.from, target())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                restore(question.key, question.text, before)
                onError("Couldn't translate", e)
            }
        }
    }

    /** Asks which language a message is really in. */
    fun askLanguage(key: String, text: String) {
        _question.value = TranslationQuestion.Language(key, text, (_shown.value[key] as? MessageTranslation.Done)?.from)
    }

    fun dismissQuestion() {
        _question.value = null
    }

    /** Fetches the languages auto-translate is waiting for. */
    fun downloadWanted() {
        val languages = _wanted.value - MessageTranslator.downloaded.value.orEmpty()
        scope.launch {
            try {
                MessageTranslator.download(languages)
                _wanted.update { it - MessageTranslator.downloaded.value.orEmpty() }
                if (_wanted.value.isEmpty()) wantedFor.clear()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError("Couldn't download ${Languages.names(languages)}", e)
            }
        }
    }

    fun declineWanted() {
        declined += wantedFor
        wantedFor.clear()
        _wanted.value = emptySet()
    }

    /** Back to just the message, and auto-translate leaves it that way. */
    fun hide(key: String) {
        _shown.value[key]?.let { settled[key] = it.source }
        _shown.update { it - key }
    }

    /** Auto-translate was turned off: takes away what it added. */
    fun autoOff() {
        settled.clear()
        declined.clear()
        wantedFor.clear()
        _wanted.value = emptySet()
        _shown.update { all -> all.filterValues { !(it is MessageTranslation.Done && it.automatic) } }
    }

    fun clear() {
        job.cancelChildren()
        settled.clear()
        declined.clear()
        wantedFor.clear()
        _shown.value = emptyMap()
        _question.value = null
        _wanted.value = emptySet()
    }

    /** Finishes a message that's shown as being worked on. */
    private suspend fun run(key: String, text: String, from: String, to: String) {
        // Hidden while its language was downloading, or edited and asked for again.
        val working = MessageTranslation.Working(text)
        if (_shown.value[key] != working) return
        val translated = MessageTranslator.translate(text, from, to)
        _shown.update {
            if (it[key] != working) it else it + (key to MessageTranslation.Done(text, translated, from, to, automatic = false))
        }
    }

    private fun restore(key: String, text: String, before: MessageTranslation?) {
        _shown.update { all ->
            when {
                all[key] != MessageTranslation.Working(text) -> all
                before == null || before is MessageTranslation.Working -> all - key
                else -> all + (key to before)
            }
        }
    }

    private companion object {
        /** Unasked, a wrong guess is worse than none. */
        const val AUTO_CONFIDENCE = 0.7f

        /** Asked for, so it's likely foreign: take the best guess, and the user can correct it. */
        const val ASKED_CONFIDENCE = 0.3f
    }
}
