package app.nectar.translation

import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.languageid.LanguageIdentificationOptions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Translates on the phone with Google's ML Kit. The text never leaves it: each
 * language is a file of about 30 MB, fetched once. ML Kit does send Google
 * usage figures (languages, timings, errors), which it offers no way to turn off.
 *
 * Everything runs on the main thread except ML Kit's own work, which it does
 * on its own threads.
 */
object MessageTranslator {

    /** Roughly what each language takes up, for telling people before they fetch one. */
    const val LANGUAGE_MB = 30

    private const val OPEN_TRANSLATORS = 2

    /** Outlives any screen, so leaving a chat doesn't lose track of a download. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Codes of every language it can translate. */
    val supported: Set<String> by lazy { TranslateLanguage.getAllLanguages().toSet() }

    private val _downloaded = MutableStateFlow<Set<String>?>(null)

    /** Languages on this phone; null until [refresh] has looked. */
    val downloaded: StateFlow<Set<String>?> = _downloaded.asStateFlow()

    private val _downloading = MutableStateFlow<Set<String>>(emptySet())
    val downloading: StateFlow<Set<String>> = _downloading.asStateFlow()

    private val downloads = HashMap<String, Deferred<Unit>>()

    /** One text at a time: each translator holds its languages in memory. */
    private val lock = Mutex()
    private val open = LinkedHashMap<Pair<String, String>, Translator>()

    private val detector by lazy {
        LanguageIdentification.getClient(LanguageIdentificationOptions.Builder().setConfidenceThreshold(0.01f).build())
    }

    /** Looks up which languages are on the phone. */
    suspend fun refresh(): Set<String> = onMain {
        val models = RemoteModelManager.getInstance().getDownloadedModels(TranslateRemoteModel::class.java).await().orEmpty()
        val languages = models.mapTo(HashSet()) { it.language }
        _downloaded.value = languages
        languages
    }

    /** Which of [from] and [to] have to be downloaded first. English comes with ML Kit. */
    suspend fun missing(from: String, to: String): Set<String> {
        val have = downloaded.value ?: refresh()
        return setOf(from, to) - have - Languages.ENGLISH
    }

    /** Fetches [languages], or joins a download already under way. */
    suspend fun download(languages: Collection<String>) {
        onMain {
            languages.map { language ->
                downloads.getOrPut(language) {
                    _downloading.update { it + language }
                    scope.async {
                        try {
                            onMain {
                                RemoteModelManager.getInstance()
                                    .download(modelOf(language), DownloadConditions.Builder().build())
                                    .await()
                            }
                            refresh()
                            Unit
                        } finally {
                            downloads.remove(language)
                            _downloading.update { it - language }
                        }
                    }
                }
            }.awaitAll()
        }
    }

    suspend fun delete(language: String) {
        onMain {
            lock.withLock {
                open.keys.filter { language == it.first || language == it.second }.forEach { open.remove(it)?.close() }
                RemoteModelManager.getInstance().deleteDownloadedModel(modelOf(language)).await()
            }
            refresh()
        }
    }

    /**
     * The language [text] is in, or null if that's not at least [minConfidence]
     * certain. [writesJapanese] says whether whoever wrote it does elsewhere.
     */
    suspend fun identify(text: String, minConfidence: Float, writesJapanese: () -> Boolean): String? {
        val words = TranslationText.words(text)
        if (words.isEmpty()) return null
        val byScript = Languages.fromScript(words)
        if (byScript != null && byScript != "zh") return byScript
        return onMain {
            val guesses = detector.identifyPossibleLanguages(words).await().orEmpty()
                .map { Languages.Guess(it.languageTag, it.confidence) }
            if (byScript != null) Languages.orJapanese(writesJapanese(), guesses) else Languages.best(guesses, supported, minConfidence)
        }
    }

    /** [text] in [to]. Both languages must be on the phone (see [missing]). */
    suspend fun translate(text: String, from: String, to: String): String = onMain {
        lock.withLock {
            val translator = translator(from, to)
            buildString {
                for (piece in TranslationText.pieces(text)) {
                    append(if (piece.translate) translator.translate(piece.text).await() ?: piece.text else piece.text)
                }
            }
        }
    }

    private fun translator(from: String, to: String): Translator {
        val pair = from to to
        // Back in at the end, so the one used longest ago is the one to close.
        val translator = open.remove(pair)
            ?: Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(from).setTargetLanguage(to).build())
        open[pair] = translator
        while (open.size > OPEN_TRANSLATORS) open.remove(open.keys.first())?.close()
        return translator
    }

    private fun modelOf(language: String) = TranslateRemoteModel.Builder(language).build()

    /** ML Kit's native code may not load on every phone; that shouldn't take the app down. */
    private suspend fun <T> onMain(block: suspend () -> T): T = withContext(Dispatchers.Main.immediate) {
        try {
            block()
        } catch (e: LinkageError) {
            throw IllegalStateException("translation doesn't work on this phone", e)
        }
    }

    private suspend fun <T> Task<T>.await(): T? = suspendCancellableCoroutine { cont ->
        addOnCompleteListener { done ->
            when {
                done.isSuccessful -> cont.resume(done.result)
                done.isCanceled -> cont.cancel()
                else -> cont.resumeWithException(done.exception ?: IllegalStateException("translation failed"))
            }
        }
    }
}
