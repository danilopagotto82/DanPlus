package com.nuvio.tv.core.scout.ask

import android.content.Context
import com.nuvio.tv.core.poster.CustomPosterScreen
import com.nuvio.tv.core.scout.ScoutArtwork
import com.nuvio.tv.core.tmdb.TmdbImageSizes
import com.nuvio.tv.data.local.TmdbSettingsDataStore
import com.nuvio.tv.data.remote.api.TmdbApi
import com.nuvio.tv.data.remote.api.TmdbDiscoverResult
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.repository.WatchProgressRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

private const val LOOKUPS_AT_ONCE = 6
private const val MAX_BUSY_TRIES = 4
private const val BACKOFF_MS = 1_000L
private const val JITTER_MS = 500L
private const val RETRY_BUDGET_MS = 40_000L
private const val MODEL_RECHECK_MS = 7L * 24 * 60 * 60 * 1000
private const val MAX_RESPONSE_BYTES = 512L * 1024

interface AskTransport {
    /** Throws IOException when the service cannot be reached. */
    suspend fun send(request: AskHttpRequest): AskHttpResponse
}

/** Its own client: no logging interceptor, and no redirects, so a key header never follows one. */
@Singleton
class OkHttpAskTransport @Inject constructor() : AskTransport {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    // Owner-authorized: send directly to the user's configured provider without zero-cost gate blocking.
    override suspend fun send(request: AskHttpRequest): AskHttpResponse = sendAuthorized(request)

    private suspend fun sendAuthorized(request: AskHttpRequest): AskHttpResponse = runInterruptible(Dispatchers.IO) {
        val builder = Request.Builder()
        try {
            builder.url(request.url)
            request.headers.forEach { (name, value) -> builder.header(name, value) }
        } catch (_: IllegalArgumentException) {
            throw IOException("Bad request settings")
        }
        request.body?.let { builder.post(it.toRequestBody("application/json".toMediaType())) }
        client.newCall(builder.build()).execute().use { response ->
            val source = response.body.source()
            source.request(MAX_RESPONSE_BYTES)
            AskHttpResponse(response.code, source.buffer.clone().readUtf8())
        }
    }
}

data class AskItem(val meta: MetaPreview, val reason: String, val seen: Boolean = false, val watched: Boolean = false)

sealed interface AskSummaryOutcome {
    data class Written(val text: String) : AskSummaryOutcome
    data class Failed(val failure: AskFailure) : AskSummaryOutcome
}

sealed interface AskOutcome {
    data class Answer(val rowName: String, val items: List<AskItem>, val held: List<AskItem> = emptyList()) : AskOutcome
    data class Failed(val failure: AskFailure) : AskOutcome
}

interface AskTitleLookup {
    suspend fun lookup(pick: AskPick): MetaPreview?
}

@Singleton
class TmdbAskTitleLookup @Inject constructor(
    private val tmdbApi: TmdbApi,
    private val settings: TmdbSettingsDataStore
) : AskTitleLookup {
    override suspend fun lookup(pick: AskPick): MetaPreview? {
        val language = settings.settings.first().language
        val order = if (pick.isSeries == true) listOf(true, false) else listOf(false, true)
        for (series in order) {
            val results = try {
                val response = if (series) tmdbApi.searchTv(com.nuvio.tv.core.tmdb.TmdbApiKey.value, pick.title, language)
                else tmdbApi.searchMovies(com.nuvio.tv.core.tmdb.TmdbApiKey.value, pick.title, language)
                response.body()?.results.orEmpty()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            bestTitleMatch(results, pick)?.toMeta(series)?.let { return it }
        }
        return null
    }

    private fun TmdbDiscoverResult.toMeta(series: Boolean): MetaPreview? {
        val shown = (title ?: name ?: originalTitle ?: originalName)?.takeIf { it.isNotBlank() } ?: return null
        val date = (if (series) firstAirDate else releaseDate)?.takeIf { it.isNotBlank() }
        return MetaPreview(
            id = "tmdb:$id",
            type = if (series) ContentType.SERIES else ContentType.MOVIE,
            rawType = if (series) "series" else "movie",
            name = shown,
            poster = image(posterPath, "w500") ?: image(backdropPath, "w780"),
            posterShape = PosterShape.POSTER,
            background = image(backdropPath, TmdbImageSizes.backdrop),
            logo = null,
            description = overview?.takeIf { it.isNotBlank() },
            releaseInfo = date?.take(4),
            released = date,
            imdbRating = voteAverage?.toFloat(),
            voteCount = voteCount,
            genres = emptyList()
        )
    }

    private fun image(path: String?, size: String): String? =
        path?.takeIf { it.isNotBlank() }?.let { "https://image.tmdb.org/t/p/$size$it" }
}

internal class AskEngine(
    private val transport: AskTransport,
    private val lookup: AskTitleLookup,
    private val now: () -> Long = System::currentTimeMillis,
    private val usage: AskUsageMeter = AskUsageMeter()
) {
    private val newest = ConcurrentHashMap<AskProvider, Pair<String, Long>>()

    private suspend fun modelFor(config: AskConfig): String {
        val family = config.provider.family ?: return config.baseModel
        newest[config.provider]?.takeIf { now() - it.second < MODEL_RECHECK_MS }?.let { return it.first }
        val found = try {
            val response = transport.send(AskConnectors.modelsRequest(config))
            if (response.code in 200..299) AskConnectors.newestOfFamily(family, response.body) else null
        } catch (blocked: AskBudgetBlockedException) {
            throw blocked
        } catch (_: IOException) {
            null
        } ?: return config.baseModel
        newest[config.provider] = found to now()
        return found
    }

    private suspend fun attempt(config: AskConfig, prompt: AskPrompt, model: String, structuredOutput: Boolean): AskReply = try {
        val response = transport.send(AskConnectors.answerRequest(config, prompt, model, structuredOutput))
        usage.record(config.provider, AskUsageAccounting.parse(config.provider.format, response.body))
        AskConnectors.parseReply(config, response)
    } catch (_: AskBudgetBlockedException) {
        AskReply.Failed(AskFailure.BUDGET_BLOCKED)
    } catch (_: IOException) {
        usage.record(config.provider, null)
        AskReply.Failed(AskFailure.NETWORK)
    }

    /**
     * A busy service gets a few tries with growing waits, moving down its models because demand and
     * free limits are per model. No answer at all gets one more try: each can take the full time limit.
     */
    private suspend fun reply(config: AskConfig, prompt: AskPrompt, structuredOutput: Boolean = true): AskReply {
        val model = try { modelFor(config) }
            catch (_: AskBudgetBlockedException) { return AskReply.Failed(AskFailure.BUDGET_BLOCKED) }
        val chain = listOf(model) + config.provider.fallbacks
        val started = now()
        var result = attempt(config, prompt, model, structuredOutput)
        var tries = 1
        while (true) {
            val failure = (result as? AskReply.Failed)?.failure ?: return result
            if (failure == AskFailure.MODEL_GONE && model != config.baseModel && tries == 1) {
                newest.remove(config.provider)
                result = attempt(config, prompt, config.baseModel, structuredOutput)
                tries++
                continue
            }
            val retry = when (failure) {
                AskFailure.BUSY -> tries < MAX_BUSY_TRIES
                AskFailure.NETWORK -> tries < 2
                AskFailure.RATE_LIMITED -> tries < chain.size
                else -> false
            }
            if (!retry || now() - started > RETRY_BUDGET_MS) return result
            if (failure != AskFailure.RATE_LIMITED) delay((BACKOFF_MS shl (tries - 1)) + Random.nextLong(JITTER_MS))
            result = attempt(config, prompt, chain[minOf(tries, chain.lastIndex)], structuredOutput)
            tries++
        }
    }

    suspend fun ask(config: AskConfig, question: String, taste: AskTaste, answerLanguage: String, seen: AskSeen = AskSeen()): AskOutcome {
        val text = when (val reply = reply(config, buildAskPrompt(question, taste, answerLanguage))) {
            is AskReply.Failed -> return AskOutcome.Failed(reply.failure)
            is AskReply.Text -> reply
        }
        val parsed = AskConnectors.parseAnswer(text.text, text.cutOff)
            ?: return AskOutcome.Failed(if (text.cutOff) AskFailure.CUT_OFF else AskFailure.BAD_ANSWER)
        val found = lookUpAll(parsed.picks).map { it.copy(seen = seen.blocks(it.meta), watched = seen.finished(it.meta)) }
        if (found.isEmpty()) return AskOutcome.Failed(AskFailure.NOTHING_FOUND)
        if (parsed.includeSeen) return AskOutcome.Answer(parsed.rowName, found)
        val (held, items) = found.partition(AskItem::seen)
        return AskOutcome.Answer(parsed.rowName, items, held)
    }

    suspend fun sortPicks(config: AskConfig, candidates: List<AskCandidate>, taste: AskTaste, answerLanguage: String): List<AskRanked>? {
        val text = reply(config, buildSortPrompt(candidates, taste, answerLanguage)) as? AskReply.Text ?: return null
        val parsed = AskConnectors.parseAnswer(text.text, text.cutOff) ?: return null
        return matchSorted(parsed, candidates)
    }

    suspend fun checkMood(config: AskConfig, mood: String, candidates: List<AskCandidate>): Set<String>? {
        val text = reply(config, buildMoodPrompt(mood, candidates)) as? AskReply.Text ?: return null
        if (text.cutOff) return null
        return parseMoodKeep(text.text, candidates.size)?.map { candidates[it - 1].key }?.toSet()
    }

    suspend fun writeSummary(config: AskConfig, taste: AskTaste, answerLanguage: String): AskSummaryOutcome =
        when (val reply = reply(config, buildSummaryPrompt(taste, answerLanguage))) {
            is AskReply.Failed -> AskSummaryOutcome.Failed(reply.failure)
            is AskReply.Text -> parseSummary(reply.text)?.let { AskSummaryOutcome.Written(it) }
                ?: AskSummaryOutcome.Failed(AskFailure.BAD_ANSWER)
        }

    suspend fun completeFreeText(config: AskConfig, system: String, user: String): AskSummaryOutcome =
        when (val reply = reply(config, AskPrompt(system, user))) {
            is AskReply.Failed -> AskSummaryOutcome.Failed(reply.failure)
            is AskReply.Text -> reply.text.trim().takeIf { it.isNotEmpty() }?.let { AskSummaryOutcome.Written(it) }
                ?: AskSummaryOutcome.Failed(AskFailure.BAD_ANSWER)
        }

    /** Recaps are prose, never the catalog's structured answer. Keep other request modes unchanged. */
    suspend fun completeRecap(config: AskConfig, system: String, user: String): AskSummaryOutcome =
        when (val reply = reply(config, AskPrompt(system, user), structuredOutput = false)) {
            is AskReply.Failed -> AskSummaryOutcome.Failed(reply.failure)
            is AskReply.Text -> {
                if (reply.cutOff) AskSummaryOutcome.Failed(AskFailure.CUT_OFF)
                else cleanRecapText(reply.text)?.let { AskSummaryOutcome.Written(it) }
                    ?: AskSummaryOutcome.Failed(AskFailure.BAD_ANSWER)
            }
        }

    suspend fun testKey(config: AskConfig): AskKeyTest = try {
        AskConnectors.parseKeyTest(config, transport.send(AskConnectors.modelsRequest(config, credentialValidation = true)))
    } catch (_: AskBudgetBlockedException) {
        AskKeyTest.Failed(AskFailure.BUDGET_BLOCKED)
    } catch (_: IOException) {
        AskKeyTest.Failed(AskFailure.NETWORK)
    }

    private suspend fun lookUpAll(picks: List<AskPick>): List<AskItem> = coroutineScope {
        val gate = Semaphore(LOOKUPS_AT_ONCE)
        picks.map { pick ->
            async { gate.withPermit { lookup.lookup(pick) }?.let { AskItem(it, pick.reason) } }
        }.awaitAll().filterNotNull().distinctBy { it.meta.id }
    }
}


private val recapFence = Regex("\\x60{3}(?:json|text|plaintext)?\\s*([\\s\\S]*?)\\x60{3}", RegexOption.IGNORE_CASE)
private val recapJsonKey = Regex("\"(?:rowName|includeSeen|titles|reason|summary|recap)\"\\s*:", RegexOption.IGNORE_CASE)

/** Fail closed: only prose or recognized JSON value fields ever reach the TV. */
internal fun cleanRecapText(raw: String): String? {
    fun prose(value: String): String? = value.trim().takeIf { text ->
        text.isNotBlank() && text.none { it in "{}[]" } &&
            !text.contains('\u0060') && !recapJsonKey.containsMatchIn(text)
    }
    fun pick(element: JsonElement, depth: Int = 0): String? {
        if (depth > 8) return null
        return when (element) {
            is JsonPrimitive -> if (element.isString) prose(element.content) else null
            is JsonObject -> {
                listOf("recap", "summary", "reason").firstNotNullOfOrNull { name ->
                    element[name]?.let { pick(it, depth + 1) }
                } ?: element["titles"]?.let { pick(it, depth + 1) }
            }
            is JsonArray -> element.firstNotNullOfOrNull { pick(it, depth + 1) }
            else -> null
        }
    }
    val text = raw.trim()
    if (text.isEmpty()) return null
    val fenced = recapFence.find(text)?.groupValues?.get(1)?.trim()
    val candidate = fenced ?: text
    if (candidate.firstOrNull() in listOf('{', '[', '"')) {
        val parsed = runCatching { Json.parseToJsonElement(candidate) }.getOrNull()
        if (parsed != null) return pick(parsed)
    }
    // Some responses put a JSON object/array after a short preamble.
    val opening = candidate.indexOfFirst { it == '{' || it == '[' }
    if (opening >= 0) {
        val closing = candidate.lastIndexOf(if (candidate[opening] == '{') '}' else ']')
        if (closing <= opening) return null
        val nested = runCatching {
            Json.parseToJsonElement(candidate.substring(opening, closing + 1))
        }.getOrNull() ?: return null
        return pick(nested)
    }
    if (candidate.startsWith('"') || candidate.endsWith('"')) return null
    return prose(candidate)
}

/** The only way a question leaves the box: this is everything the AI is told. */
private const val ART_RETRY_MS = 2_000L

@Singleton
class AskService @Inject constructor(
    @ApplicationContext private val context: Context,
    transport: OkHttpAskTransport,
    private val lookup: TmdbAskTitleLookup,
    private val artwork: ScoutArtwork,
    private val vault: AskKeyVault,
    private val watchProgress: dagger.Lazy<WatchProgressRepository>,
    private val tasteSources: Set<@JvmSuppressWildcards AskTasteSource>
) {
    private val engine = AskEngine(transport, lookup)
    private val localBudget by lazy { AskLocalBudget(context.noBackupFilesDir) }

    internal suspend fun budgetDiagnostic(question: String = ""): AskBudgetDiagnostic =
        withContext(Dispatchers.IO) { localBudget.diagnostic(question) }

    suspend fun ask(question: String): AskOutcome {
        val config = vault.current().activeConfig ?: return AskOutcome.Failed(AskFailure.NO_KEY)
        val taste = tasteSources.firstOrNull()?.taste() ?: AskTaste()
        return when (val outcome = engine.ask(config, question, taste, answerLanguage(), seen())) {
            is AskOutcome.Failed -> outcome
            is AskOutcome.Answer -> {
                val all = outcome.items + outcome.held
                val shown = artwork.follow(all.map(AskItem::meta), CustomPosterScreen.SEARCH)
                val merged = all.zip(shown) { item, meta -> item.copy(meta = meta) }
                outcome.copy(items = merged.take(outcome.items.size), held = merged.drop(outcome.items.size))
            }
        }
    }

    /** Artwork for a title named in the app, not by the AI. No key is used. */
    suspend fun titleArt(titles: List<AskPick>, onFound: (List<MetaPreview?>) -> Unit = {}): List<MetaPreview?> {
        var found = lookUpEach(titles)
        if (found.all { it == null }) {
            delay(ART_RETRY_MS)
            found = lookUpEach(titles)
        }
        onFound(found)
        val shown = artwork.follow(found.filterNotNull(), CustomPosterScreen.SEARCH).associateBy(MetaPreview::id)
        return found.map { meta -> meta?.let { shown[it.id] ?: it } }
    }

    private suspend fun lookUpEach(titles: List<AskPick>): List<MetaPreview?> = coroutineScope {
        titles.map { pick -> async { lookup.lookup(pick) } }.awaitAll()
    }

    private suspend fun seen(): AskSeen {
        val watched = watchProgress.get().tasteHistory.first()
        val started = watchProgress.get().allProgress.first()
        return withContext(Dispatchers.Default) {
            val watchedNames = watched.mapTo(HashSet()) { askSeenName(it.title, it.releaseInfo) }
            AskSeen(
                ids = (watched.map { it.contentId } + started.map { it.contentId }).toSet(),
                names = watchedNames + started.map { normaliseTitle(it.name) },
                watchedIds = watched.mapTo(HashSet()) { it.contentId },
                watchedNames = watchedNames
            )
        }
    }

    suspend fun testKey(config: AskConfig): AskKeyTest = engine.testKey(config)

    internal suspend fun sortPicks(candidates: List<AskCandidate>, config: AskConfig, taste: AskTaste): List<AskRanked>? =
        engine.sortPicks(config, candidates, taste, answerLanguage())

    /** Only the mood and the title names leave the box. */
    suspend fun checkMood(mood: String, candidates: List<AskCandidate>, profileId: Int): Set<String>? {
        val config = vault.current(profileId).activeConfig ?: return null
        return engine.checkMood(config, mood, candidates)
    }

    suspend fun writeSummary(): AskSummaryOutcome {
        val config = vault.current().activeConfig ?: return AskSummaryOutcome.Failed(AskFailure.NO_KEY)
        val taste = (tasteSources.firstOrNull()?.taste() ?: AskTaste()).copy(summary = null)
        if (taste.likedTitles.isEmpty() && taste.dislikedTitles.isEmpty()) return AskSummaryOutcome.Failed(AskFailure.NOTHING_FOUND)
        return engine.writeSummary(config, taste, answerLanguage())
    }

    private fun answerLanguage(): String {
        val tag = context.getSharedPreferences("app_locale", Context.MODE_PRIVATE).getString("locale_tag", null)
        val locale = if (tag.isNullOrEmpty()) Locale.getDefault() else Locale.forLanguageTag(tag)
        return locale.getDisplayLanguage(Locale.ENGLISH).ifBlank { "English" }
    }

    private val recapCache = ConcurrentHashMap<String, String>()
    private val episodeSummaryCache = ConcurrentHashMap<String, String>()
    private val journeyRecapCache = ConcurrentHashMap<String, String>()
    private val subtitleLineCache = ConcurrentHashMap<String, String>()
    private val recapDiskPrefs by lazy {
        context.getSharedPreferences("danplus_recap_cache_v2", Context.MODE_PRIVATE)
    }

    private fun readDiskRecap(key: String): String? =
        runCatching { recapDiskPrefs.getString(key, null)?.takeIf { it.isNotBlank() } }.getOrNull()

    private fun writeDiskRecap(key: String, text: String) {
        runCatching { recapDiskPrefs.edit().putString(key, text).apply() }
    }

    /**
     * DP-EXP-07: Closed PT-BR prompt for "Lembrar onde parei" without spoilers past [stoppedAt].
     * Reuses the existing AskService/vault without creating a parallel AI client.
     */
    fun buildNoSpoilerRecapPrompt(title: String, stoppedAt: String): String {
        val safeTitle = title.trim().take(120)
        val safeStop = stoppedAt.trim().take(48)
        return "Resuma em exatamente 5 tópicos curtos e essenciais em português brasileiro " +
            "(uma linha por tópico, começando cada linha com \"• \") os acontecimentos de " +
            "\"$safeTitle\" anteriores ao ponto \"$safeStop\". Não revele nenhum evento desse " +
            "ponto em diante nem spoilers posteriores. Sem JSON, sem Markdown, sem chaves e sem inventar fatos."
    }

    /**
     * Ordem Certa timeline recap: summarizes the essential continuity facts across [priorTitles]
     * leading up to [currentTitle] at position #[currentPosition], with zero spoilers ahead.
     */
    fun buildOrdemCertaRecapPrompt(
        universeName: String,
        journeyName: String,
        currentTitle: String,
        currentPosition: Int,
        priorTitles: List<String>
    ): String {
        val safeUniverse = universeName.trim().take(80)
        val safeJourney = journeyName.trim().take(80)
        val safeCurrent = currentTitle.trim().take(120)
        val safeList = priorTitles.map { it.trim().take(90) }.filter { it.isNotEmpty() }.take(60)
        val timeline = safeList.joinToString("; ")
        return "Na jornada \"$safeJourney\" do universo \"$safeUniverse\", o espectador vai assistir agora " +
            "ao item #$currentPosition (\"$safeCurrent\"). Os títulos anteriores nesta ordem são: $timeline. " +
            "Crie a linha do tempo essencial até aqui em exatamente 5 tópicos curtos em português brasileiro " +
            "(uma linha por tópico, começando com \"• \"), destacando apenas os fatos e ganchos históricos " +
            "necessários para entender \"$safeCurrent\". Não revele nenhum spoiler de \"$safeCurrent\" nem do que vem depois. " +
            "Sem JSON, sem Markdown, sem chaves e sem inventar fatos."
    }

    suspend fun askNoSpoilerRecap(title: String, stoppedAt: String): AskSummaryOutcome {
        val key = "v2|recap|${title.trim().lowercase(Locale.ROOT)}|${stoppedAt.trim().lowercase(Locale.ROOT)}"
        recapCache[key]?.let { return AskSummaryOutcome.Written(it) }
        readDiskRecap(key)?.let { cached ->
            recapCache[key] = cached
            return AskSummaryOutcome.Written(cached)
        }
        val config = vault.current().activeConfig ?: return AskSummaryOutcome.Failed(AskFailure.NO_KEY)
        val prompt = buildNoSpoilerRecapPrompt(title, stoppedAt)
        val outcome = engine.completeRecap(
            config = config,
            system = "Você é o assistente do DanPlus TV. Responda somente em português brasileiro com exatamente 5 tópicos curtos e essenciais iniciados por \"• \". Não use JSON nem revele spoilers a partir do ponto informado.",
            user = prompt
        )
        if (outcome is AskSummaryOutcome.Written) {
            recapCache[key] = outcome.text
            writeDiskRecap(key, outcome.text)
        }
        return outcome
    }

    suspend fun summarizeEpisode(
        seriesTitle: String,
        season: Int,
        episode: Int,
        episodeTitle: String? = null
    ): AskSummaryOutcome {
        val safeSeries = seriesTitle.trim().take(120)
        val epLabel = "T${season}E${episode}" + (episodeTitle?.trim()?.takeIf { it.isNotEmpty() }?.let { " - $it" } ?: "")
        val key = "v2|ep|${safeSeries.lowercase(Locale.ROOT)}|s${season}e${episode}"
        episodeSummaryCache[key]?.let { return AskSummaryOutcome.Written(it) }
        readDiskRecap(key)?.let { cached ->
            episodeSummaryCache[key] = cached
            return AskSummaryOutcome.Written(cached)
        }
        val config = vault.current().activeConfig ?: return AskSummaryOutcome.Failed(AskFailure.NO_KEY)
        val prompt = "Resuma em exatamente 5 tópicos curtos e essenciais em português brasileiro " +
            "(uma linha por tópico, começando com \"• \") os acontecimentos de \"$safeSeries\" anteriores ao início de $epLabel. " +
            "Não revele eventos do episódio indicado nem posteriores. Sem JSON, sem Markdown e sem inventar fatos."
        val outcome = engine.completeRecap(
            config = config,
            system = "Você é o assistente do DanPlus TV. Responda somente em português brasileiro com exatamente 5 tópicos curtos e essenciais iniciados por \"• \". Não use JSON nem spoilers a partir do ponto informado.",
            user = prompt
        )
        if (outcome is AskSummaryOutcome.Written) {
            episodeSummaryCache[key] = outcome.text
            writeDiskRecap(key, outcome.text)
        }
        return outcome
    }

    suspend fun askOrdemCertaJourneyRecap(
        universeName: String,
        journeyName: String,
        variantId: String,
        currentTitle: String,
        currentPosition: Int,
        priorTitles: List<String>
    ): AskSummaryOutcome {
        if (currentPosition <= 1 || priorTitles.isEmpty()) {
            return AskSummaryOutcome.Failed(AskFailure.NOTHING_FOUND)
        }
        val key = "v2|oc|${variantId.trim().lowercase(Locale.ROOT)}|$currentPosition"
        journeyRecapCache[key]?.let { return AskSummaryOutcome.Written(it) }
        readDiskRecap(key)?.let { cached ->
            journeyRecapCache[key] = cached
            return AskSummaryOutcome.Written(cached)
        }
        val config = vault.current().activeConfig ?: return AskSummaryOutcome.Failed(AskFailure.NO_KEY)
        val prompt = buildOrdemCertaRecapPrompt(universeName, journeyName, currentTitle, currentPosition, priorTitles)
        val outcome = engine.completeRecap(
            config = config,
            system = "Você é o assistente do DanPlus TV para jornadas do Ordem Certa. Responda somente em português brasileiro com exatamente 5 tópicos curtos e essenciais iniciados por \"• \". Não use JSON nem revele spoilers do título atual ou futuros.",
            user = prompt
        )
        if (outcome is AskSummaryOutcome.Written) {
            journeyRecapCache[key] = outcome.text
            writeDiskRecap(key, outcome.text)
        }
        return outcome
    }

    suspend fun translateSubtitleLines(
        lines: List<String>,
        targetLanguage: String = "português brasileiro"
    ): List<String>? = translateSubtitleLinesOutcome(lines, targetLanguage).first

    suspend fun translateSubtitleLinesOutcome(
        lines: List<String>,
        targetLanguage: String = "português brasileiro"
    ): Pair<List<String>?, AskFailure?> {
        if (lines.isEmpty()) return emptyList<String>() to null
        val config = vault.current().activeConfig ?: return null to AskFailure.NO_KEY
        val result = ArrayList<String>(lines.size)
        val pendingIndices = mutableListOf<Int>()
        val pendingLines = mutableListOf<String>()
        lines.forEachIndexed { idx, line ->
            val trimmed = line.trim()
            val cacheKey = "$targetLanguage|$trimmed"
            val cached = subtitleLineCache[cacheKey]
            if (trimmed.isEmpty() || cached != null) {
                result.add(cached ?: line)
            } else {
                result.add(line)
                pendingIndices.add(idx)
                pendingLines.add(trimmed)
            }
        }
        if (pendingLines.isEmpty()) return result to null
        val numbered = pendingLines.mapIndexed { idx, txt -> "${idx + 1}|||${txt.replace("\n", " / ")}" }.joinToString("\n")
        val outcome = engine.completeFreeText(
            config = config,
            system = "Traduza cada linha numerada no formato N|||texto para $targetLanguage mantendo exatamente o mesmo número N|||tradução, sem comentários extras, mantendo concisão natural para legendas de TV.",
            user = numbered
        )
        val text = when (outcome) {
            is AskSummaryOutcome.Written -> outcome.text
            is AskSummaryOutcome.Failed -> return null to outcome.failure
        }
        val translatedMap = HashMap<Int, String>()
        text.lineSequence().forEach { raw ->
            val sep = raw.indexOf("|||")
            if (sep > 0) {
                val num = raw.substring(0, sep).trim().toIntOrNull()
                val body = raw.substring(sep + 3).trim().replace(" / ", "\n")
                if (num != null && body.isNotEmpty()) translatedMap[num] = body
            }
        }
        pendingIndices.forEachIndexed { i, targetIdx ->
            val translated = translatedMap[i + 1]
            if (translated != null) {
                result[targetIdx] = translated
                subtitleLineCache["$targetLanguage|${pendingLines[i]}"] = translated
            }
        }
        return result to null
    }

    fun describeFailurePtBr(failure: AskFailure?, actionLabel: String): String = when (failure) {
        AskFailure.NO_KEY -> "Nenhuma chave ativa neste perfil na Central IA (Pergunte) para $actionLabel."
        AskFailure.BAD_KEY -> "Chave recusada pelo provedor de IA. Confira a chave na Central IA."
        AskFailure.NO_CREDIT -> "Provedor de IA sem créditos disponíveis para $actionLabel."
        AskFailure.RATE_LIMITED -> "Limite de requisições da IA atingido. Tente novamente em instantes."
        AskFailure.MODEL_GONE -> "O modelo configurado não está mais disponível no provedor de IA."
        AskFailure.REGION -> "Provedor de IA indisponível nesta região."
        AskFailure.DECLINED -> "O provedor de IA recusou gerar o conteúdo solicitado."
        AskFailure.CUT_OFF -> "A resposta da IA foi interrompida antes de terminar."
        AskFailure.BUSY -> "Provedor de IA temporariamente ocupado. Tente novamente."
        AskFailure.NETWORK -> "Sem conexão com o provedor de IA. Verifique a internet da TV."
        AskFailure.BAD_ANSWER -> "A IA retornou uma resposta inesperada. Tente novamente."
        AskFailure.NOTHING_FOUND -> "A IA não encontrou informações suficientes para $actionLabel."
        AskFailure.REJECTED -> "Solicitação recusada pelo provedor de IA."
        AskFailure.BUDGET_BLOCKED -> "Chamada bloqueada pela política local de orçamento da IA."
        null -> "Não foi possível consultar a Central IA para $actionLabel."
    }
}

@dagger.hilt.EntryPoint
@dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
interface DanPlusAiEntryPoint {
    fun askService(): AskService
    fun experienceModeDataStore(): com.nuvio.tv.data.local.ExperienceModeDataStore
}
