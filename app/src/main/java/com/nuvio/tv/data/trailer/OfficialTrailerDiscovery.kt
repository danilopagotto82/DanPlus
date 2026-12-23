package com.nuvio.tv.data.trailer

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.text.Normalizer
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Official metadata discovery. Transport and quota are supplied only by an authorized caller.
 * A null result means unavailable/incomplete, not that no trailer exists. */
internal fun simplifiedExtraReferences(
    references: List<com.nuvio.tv.domain.model.MetaTrailer>, accessAvailable: Boolean
): List<com.nuvio.tv.domain.model.MetaTrailer> {
    if (!accessAvailable) return emptyList()
    val types = setOf("teaser", "clip", "featurette", "behind the scenes", "bloopers", "interview")
    return references.filter {
        it.source.equals("TMDB", ignoreCase = true) &&
            it.type?.trim()?.lowercase(Locale.ROOT) in types &&
            it.ytId?.matches(Regex("[A-Za-z0-9_-]{11}")) == true
    }.distinctBy { it.ytId }
}

internal enum class OfficialExtraCategory { BEHIND_SCENES, TEASER, INTERVIEW, MAKING_OF, OTHER }
internal fun officialExtraCategory(reference: com.nuvio.tv.domain.model.MetaTrailer): OfficialExtraCategory =
    when (reference.type?.trim()?.lowercase(Locale.ROOT)) {
        "behind the scenes" -> OfficialExtraCategory.BEHIND_SCENES
        "teaser" -> OfficialExtraCategory.TEASER
        "interview" -> OfficialExtraCategory.INTERVIEW
        "featurette" -> OfficialExtraCategory.MAKING_OF
        else -> OfficialExtraCategory.OTHER
    }
internal fun groupedOfficialExtras(
    references: List<com.nuvio.tv.domain.model.MetaTrailer>, accessAvailable: Boolean
): List<com.nuvio.tv.domain.model.MetaTrailer> =
    simplifiedExtraReferences(references, accessAvailable).sortedBy { officialExtraCategory(it).ordinal }
/** Maps only a result of the existing official discovery into a non-persisted detail card. */
internal fun officialCatalogTrailer(candidate: OfficialTrailerDiscovery.Candidate,
    query: OfficialTrailerDiscovery.Query): com.nuvio.tv.domain.model.MetaTrailer {
    val kind = when (query) {
        OfficialTrailerDiscovery.Query.TEASER -> "Teaser"
        OfficialTrailerDiscovery.Query.MAKING_OF -> "Featurette"
        OfficialTrailerDiscovery.Query.INTERVIEW -> "Interview"
        OfficialTrailerDiscovery.Query.BEHIND_SCENES -> "Behind the Scenes"
        OfficialTrailerDiscovery.Query.EXTRA -> {
            val title = Normalizer.normalize(candidate.title, Normalizer.Form.NFD)
                .replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT)
            when {
                Regex("\\b(teaser)\\b").containsMatchIn(title) -> "Teaser"
                Regex("\\b(entrevista[s]?|interview[s]?)\\b").containsMatchIn(title) -> "Interview"
                "making of" in title || "featurette" in title -> "Featurette"
                "bastidores" in title || "behind the scenes" in title -> "Behind the Scenes"
                else -> "Clip"
            }
        }
        else -> "Trailer"
    }
    return com.nuvio.tv.domain.model.MetaTrailer(
        source = "YouTube", type = kind, name = candidate.title, ytId = candidate.id,
        lang = if (candidate.language == OfficialTrailerDiscovery.Language.BR_AUDIO_METADATA) "pt-BR" else null
    )
}
internal fun mergeOfficialTrailerCatalog(
    known: List<com.nuvio.tv.domain.model.MetaTrailer>,
    discovered: List<com.nuvio.tv.domain.model.MetaTrailer>
): List<com.nuvio.tv.domain.model.MetaTrailer> =
    (known + discovered)
        .mapNotNull { trailer -> trailer.ytId?.let(::youTubeVideoIdOf)?.let { it to trailer } }
        .distinctBy { it.first }
        .map { it.second }
        .sortedByDescending { it.lang.equals("pt-BR", ignoreCase = true) }

internal fun officialTrailerThumbnail(id: String?): String? =
    id?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{11}")) }?.let { "https://img.youtube.com/vi/$it/hqdefault.jpg" }

internal object CinetabPublicReferences {
    private const val MAX_PAGE_BYTES = 2 * 1024 * 1024
    private const val MAX_INDEX_BYTES = 12 * 1024 * 1024
    private const val DAY_MS = 86_400_000L
    private val slugPattern = Regex("[a-z0-9]+(?:-[a-z0-9]+)*")
    private val videoId = Regex("[A-Za-z0-9_-]{11}")
    private val scripts = Regex("""<script\b[^>]*type\s*=\s*["']application/ld\+json["'][^>]*>([\s\S]*?)</script\s*>""", RegexOption.IGNORE_CASE)
    private val anchors = Regex("""<a\b[^>]*\bhref\s*=\s*["']([^"']+)["'][^>]*>([\s\S]*?)</a\s*>""", RegexOption.IGNORE_CASE)
    private val headings = Regex("""<h[23]\b[^>]*>([\s\S]*?)</h[23]\s*>""", RegexOption.IGNORE_CASE)
    private var blocked = false
    private var catalogue: List<Work>? = null
    private var refreshAt: Long? = null
    private data class Cached(val updated: String?, val at: Long, val result: Result)
    private val cache = object : LinkedHashMap<String, Cached>(32, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Cached>?) = size > 32
    }

    data class Work(val slug: String, val kind: String, val title: String,
        val originalTitle: String, val year: Int?, val poster: String?,
        val languages: List<String> = emptyList(), val updated: String? = null)
    data class Result(val items: List<com.nuvio.tv.domain.model.MetaTrailer> = emptyList(),
        val languages: List<String> = emptyList(), val partial: Boolean = true,
        val retryable: Boolean = false)
    internal fun canRetry(retryable: Boolean, elapsedSinceResult: Long): Boolean =
        retryable && elapsedSinceResult >= 30_000L

    private fun normal(title: String): String = Normalizer.normalize(title, Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT)
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
    private fun validLanguage(s: String) = s.matches(Regex("[a-zA-Z]{2,3}(?:-[a-zA-Z]{2,4})?"))

    fun parseCatalogue(body: String): List<Work> {
        if (body.length > MAX_INDEX_BYTES) return emptyList()
        return runCatching {
            val root = JsonParser.parseString(body).asJsonObject
            val rows = root.getAsJsonArray("rows")
            require(rows.size() <= 30_000)
            val columns = root.getAsJsonArray("cols")?.map { it.asString }
            val fields = listOf("slug","type","title","original_title","year","poster_path","langs","updated")
            val positions = columns?.let { names -> fields.map { names.indexOf(it) }.also { require(it.all { p -> p >= 0 }) } }
            val result = rows.map { row ->
                val raw = row.asJsonArray
                val v = positions?.map { raw[it] } ?: raw.toList()
                require(v.size in 7..8)
                val slug = v[0].asString
                val kind = v[1].asString
                require(slug.length <= 180 && slugPattern.matches(slug) && kind in setOf("film","series"))
                val languages = v[6].asJsonArray.map { it.asString }.filter(::validLanguage).distinct()
                Work(slug,kind,v[2].asString,v[3].asString,
                    if (v[4].isJsonNull) null else v[4].asInt,
                    if (v[5].isJsonNull) null else v[5].asString,languages,
                    v.getOrNull(7)?.takeUnless { it.isJsonNull }?.asString)
            }
            require(result.distinctBy { it.kind to it.slug }.size == result.size)
            result
        }.getOrDefault(emptyList())
    }

    fun mergeCatalogue(previous: List<Work>, incoming: List<Work>): List<Work> {
        // Reject incomplete snapshots; retain known works on failure, and never regress a newer update.
        if (incoming.isEmpty() || incoming.size < previous.size) return previous
        val merged = previous.associateBy { it.kind to it.slug }.toMutableMap()
        incoming.forEach { row ->
            val key = row.kind to row.slug
            val old = merged[key]
            if (old == null || (row.updated != null && (old.updated == null || row.updated >= old.updated))) merged[key] = row
        }
        return merged.values.toList()
    }

    fun candidates(works: List<Work>, title: String, year: Int?, kind: String, poster: String?): List<Work> {
        val name = normal(title)
        val posterName = poster?.substringBefore('?')?.substringAfterLast('/')
            ?.takeIf { it.matches(Regex("[A-Za-z0-9_-]+\\.(jpg|png|webp)", RegexOption.IGNORE_CASE)) }
        val eligible = works.filter { it.kind == kind && (year == null || it.year == null || it.year == year) }
        val posterMatches = eligible.filter { posterName != null && it.poster?.substringAfterLast('/') == posterName }
        if (posterMatches.size == 1) return posterMatches
        if (year == null || name.isBlank()) return emptyList()
        val matches = eligible.filter { it.year == year && (normal(it.title) == name || normal(it.originalTitle) == name) }
        return matches.takeIf { it.size == 1 }.orEmpty()
    }

    private fun category(label: String): String? {
        val n = normal(label).replace(Regex("^\\d+\\s+"), "")
            .replace(Regex("\\s+\\d+$"), "")
        return when(n) {
            "making of", "making ofs", "bastidores" -> "Making-of"
            "featurette", "featurettes", "foco" -> "Featurettes"
            "analyses", "analysis", "analises", "analise" -> "Análises"
            "vfx", "efeitos especiais" -> "VFX"
            "deleted scenes", "deleted scenes bloopers", "cenas deletadas e erros de gravacao" -> "Cenas excluídas e erros"
            "interview", "interviews", "entrevista", "entrevistas" -> "Entrevistas"
            "podcasts" -> "Podcasts"
            "bonus", "extra", "extras" -> "Extras"
            else -> null
        }
    }
    private fun plain(html: String): String = html.replace(Regex("<[^>]*>"), " ")
        .replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'")
        .replace("&nbsp;", " ").replace(Regex("\\s+"), " ").trim()
    private fun rootPath(work: Work) = "/" + work.kind + "/" + work.slug
    private fun relative(href: String): String? {
        val h = href.replace("&amp;", "&")
        return when {
            h.startsWith("https://cinetab.tv/") -> h.removePrefix("https://cinetab.tv")
            h.startsWith("/") && !h.startsWith("//") -> h
            else -> null
        }
    }
    private fun identity(html: String, work: Work, tmdbId: Int, path: String): Boolean {
        if (html.length > MAX_PAGE_BYTES || !slugPattern.matches(work.slug) || tmdbId <= 0) return false
        val tmdbType = if (work.kind == "film") "movie" else "tv"
        val schemaType = if (work.kind == "film") "Movie" else "TVSeries"
        val expected = "https://cinetab.tv" + rootPath(work)
        return scripts.findAll(html).take(8).any { match ->
            runCatching {
                val root = JsonParser.parseString(match.groupValues[1]).asJsonObject
                val nodes = root.getAsJsonArray("@graph")?.toList() ?: listOf(root)
                nodes.any { node ->
                    if (!node.isJsonObject) false else {
                        val obj = node.asJsonObject
                        fun str(key: String) = obj.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
                        val date = str("datePublished") ?: str("startDate")
                        str("@type") == schemaType &&
                            str("sameAs") == "https://www.themoviedb.org/$tmdbType/$tmdbId" &&
                            str("url")?.substringBefore('?') in setOf(expected,"https://cinetab.tv"+path.substringBefore('?')) &&
                            (work.year == null || date == null || date.take(4) == work.year.toString())
                    }
                }
            }.getOrDefault(false)
        }
    }
    fun categoryPages(html: String, work: Work): Map<String,String> {
        val prefix = rootPath(work)+"/"
        val result = linkedMapOf<String,String>()
        for (match in anchors.findAll(html)) {
            val path = relative(match.groupValues[1])?.substringBefore('#') ?: continue
            if (!path.startsWith(prefix)) continue
            val tail = path.removePrefix(prefix)
            if (!tail.matches(Regex("[a-z0-9-]{1,40}(?:\\?lang=[a-z]{2})?"))) continue
            val name = category(plain(match.groupValues[2])) ?: continue
            result.putIfAbsent(path,name)
            if (result.size == 8) break
        }
        return result
    }

    fun parse(html: String, work: Work, tmdbId: Int, path: String = rootPath(work),
        pageCategory: String? = null): List<com.nuvio.tv.domain.model.MetaTrailer> {
        if (!identity(html,work,tmdbId,path)) return emptyList()
        val sections = headings.findAll(html).mapNotNull { h ->
            category(plain(h.groupValues[1]))?.let { h.range.first to it }
        }.toList()
        val result = linkedMapOf<String,com.nuvio.tv.domain.model.MetaTrailer>()
        for (match in anchors.findAll(html)) {
            val href = relative(match.groupValues[1]) ?: continue
            val prefix = "/video?id="+work.slug+"--"
            if (!href.startsWith(prefix)) continue
            val id = href.removePrefix(prefix).substringBefore('&')
            if (!videoId.matches(id)) continue
            val title = plain(match.groupValues[2]).takeIf { it.length in 4..200 &&
                it.any(Char::isLetter) && normal(it) !in setOf("extra","duplicate","see all","ver tudo") }
            val type = pageCategory ?: sections.lastOrNull { it.first < match.range.first }?.second ?: "Extra"
            val old = result[id]
            if (old == null || (old.name == null && title != null)) {
                result[id] = com.nuvio.tv.domain.model.MetaTrailer(source="Cinetab",type=type,name=title,ytId=id)
            }
            if (result.size >= 1500) break
        }
        return result.values.toList()
    }

    private fun fetch(path: String, max: Int, json: Boolean): String? {
        if (blocked) return null
        val connection = java.net.URL("https://cinetab.tv"+path).openConnection() as java.net.HttpURLConnection
        return try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 4000
            connection.readTimeout = 4000
            connection.setRequestProperty("User-Agent","DanPlus personal metadata/1.0")
            connection.setRequestProperty("Accept",if(json) "application/json" else "text/html")
            when(connection.responseCode) {
                401,403,429 -> { blocked=true; null }
                200 -> {
                    val contentType = if(json) "application/json" else "text/html"
                    if(connection.contentType?.startsWith(contentType,true)!=true) return null
                    connection.inputStream.use { input ->
                        val output=java.io.ByteArrayOutputStream()
                        val buffer=ByteArray(8192)
                        val deadline=System.nanoTime()+8_000_000_000L
                        while(true) {
                            if(System.nanoTime()-deadline>=0L) return null
                            val count=input.read(buffer)
                            if(count<0) break
                            if(output.size()+count>max) return null
                            output.write(buffer,0,count)
                        }
                        output.toByteArray().toString(Charsets.UTF_8)
                    }
                }
                else -> null
            }
        } catch (_: java.io.IOException) { null }
        finally { connection.disconnect() }
    }

    @Synchronized
    fun load(title: String, year: Int?, tmdbId: Int, kind: String, poster: String?,
        cacheFile: java.io.File, readIndex: () -> String): Result {
        if (tmdbId <= 0) return Result()
        val now = android.os.SystemClock.elapsedRealtime()
        val disk = android.util.AtomicFile(cacheFile)
        var works = catalogue ?: parseCatalogue(readIndex()).let { bundled ->
            val saved = runCatching {
                if (cacheFile.length() > MAX_INDEX_BYTES) emptyList()
                else parseCatalogue(disk.readFully().toString(Charsets.UTF_8))
            }.getOrDefault(emptyList())
            mergeCatalogue(bundled,saved)
        }
        catalogue = works
        // Prefer the bundled or previously authorized index for known works.
        // A catalogue refresh is useful only when the requested work is absent.
        // Any actual access refusal still stops this connector.
        if (candidates(works,title,year,kind,poster).isEmpty() &&
            !blocked && (refreshAt == null || now - requireNotNull(refreshAt) >= DAY_MS)) {
            refreshAt = now
            val fresh = fetch("/api/catalogue",MAX_INDEX_BYTES,true)
            if (fresh != null) {
                val incoming = parseCatalogue(fresh)
                val merged = mergeCatalogue(works,incoming)
                if (merged != works) {
                    works = merged
                    catalogue = works
                    val data = com.google.gson.JsonObject()
                    data.add("rows",com.google.gson.Gson().toJsonTree(works.map {
                        listOf(it.slug,it.kind,it.title,it.originalTitle,it.year,it.poster,it.languages,it.updated)
                    }))
                    cacheFile.parentFile?.mkdirs()
                    var stream: java.io.FileOutputStream? = null
                    try {
                        stream = disk.startWrite()
                        stream.write(data.toString().toByteArray(Charsets.UTF_8))
                        disk.finishWrite(stream)
                    } catch (_: java.io.IOException) { stream?.let(disk::failWrite) }
                }
            }
        }
        val work = candidates(works,title,year,kind,poster).singleOrNull() ?: return Result()
        val key = kind+":"+tmdbId+":"+work.slug
        cache[key]?.takeIf { it.updated == work.updated && now-it.at in 0L until DAY_MS }?.let { return it.result }
        if (blocked) return Result(languages=work.languages)
        val path = rootPath(work)
        val html = fetch(path,MAX_PAGE_BYTES,false)
            ?: return Result(languages=work.languages, retryable=!blocked)
        if (!identity(html,work,tmdbId,path)) return Result(languages=work.languages)
        val found = parse(html,work,tmdbId).associateBy { it.ytId }.toMutableMap()
        // Only explicit public category links on the verified work; no hidden APIs or guessed pagination.
        // Bound the total request duration and stop after an access refusal.
        val deadline = android.os.SystemClock.elapsedRealtime()+20_000L
        for ((categoryPath,name) in categoryPages(html,work)) {
            if (blocked || android.os.SystemClock.elapsedRealtime() >= deadline) break
            val body = fetch(categoryPath,MAX_PAGE_BYTES,false) ?: continue
            parse(body,work,tmdbId,categoryPath,name).forEach { extra ->
                val old=found[extra.ytId]
                if (old==null || old.type=="Extra" || old.name==null) found[extra.ytId]=extra
            }
        }
        val result = Result(found.values.take(1500),work.languages,partial=true,
            retryable=found.isEmpty() && !blocked)
        if (result.items.isNotEmpty()) cache[key]=Cached(work.updated,now,result)
        return result
    }
}

internal object OfficialTrailerDiscovery {
    const val MAX_VIDEO_DETAILS = 50
    private val videoId = Regex("[A-Za-z0-9_-]{11}")
    private fun normal(s: String) = Normalizer.normalize(s, Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT)
        .replace(Regex("[^a-z0-9]+"), " ").trim()
    data class Work(val title: String, val year: Int)
    enum class Endpoint(val path: String) { SEARCH("/youtube/v3/search"), VIDEOS("/youtube/v3/videos") }
    data class Request(val endpoint: Endpoint, val parameters: Map<String, String>) {
        val path: String get() = endpoint.path
    }
    enum class Language { BR_AUDIO_METADATA, SUBTITLE_LABEL_UNVERIFIED, UNKNOWN }
    enum class Query(val suffix: String) {
        LEGACY("trailer dublado legendado"), DUBBED("trailer dublado"), SUBTITLED("trailer legendado"),
        TRAILER("trailer"), TEASER("teaser"), MAKING_OF("making of"), INTERVIEW("entrevista"),
        BEHIND_SCENES("bastidores"), EXTRA("extras")
    }
    data class Candidate(
        val id: String, val title: String, val language: Language,
        val yearConfirmed: Boolean = false, val dubbedHint: Boolean = false
    ) {
        val languagePriority: Int get() = when {
            language == Language.BR_AUDIO_METADATA -> 0
            dubbedHint -> 1
            language == Language.SUBTITLE_LABEL_UNVERIFIED -> 2
            else -> 3
        }
        // A language label remains a hint, not proof of the actual track.
        val canAutoPlay: Boolean get() = yearConfirmed && languagePriority < 3
    }
    data class Reference(val id: String, val brazilianLocale: Boolean = false)
    fun search(work: Work, query: Query = Query.LEGACY): Request? {
        val title = work.title.trim()
        if (title.length !in 2..100 || normal(title).isBlank() ||
            (work.year !in 1888..2100 && (work.year != 0 || query == Query.LEGACY)) ||
            title.any { it.isISOControl() }) return null
        val identity = if (work.year == 0) title else title + " " + work.year
        return Request(Endpoint.SEARCH, mapOf(
            "part" to "snippet", "type" to "video", "videoEmbeddable" to "true",
            "regionCode" to "BR", "relevanceLanguage" to "pt", "safeSearch" to "strict",
            "order" to "relevance", "maxResults" to "10", "q" to (identity + " " + query.suffix)
        ))
    }

    fun canonicalSearch(text: String): Request? {
        if (text.length > 140 || text.any { it.isISOControl() }) return null
        val query = Query.entries.sortedByDescending { it.suffix.length }
            .firstOrNull { text.endsWith(" " + it.suffix) } ?: return null
        val identity = text.removeSuffix(" " + query.suffix)
        val year = identity.substringAfterLast(' ').toIntOrNull()?.takeIf { ' ' in identity && it in 1888..2100 }
        val title = if (year != null) identity.substringBeforeLast(' ') else identity
        return search(Work(title, year ?: 0), query)?.takeIf { it.parameters["q"] == text }
    }

    private fun matchesQuery(title: String, query: Query): Boolean {
        fun has(label: String) = title.contains(" $label ")
        return when (query) {
            Query.LEGACY, Query.DUBBED, Query.SUBTITLED, Query.TRAILER -> has("trailer") && !has("teaser")
            Query.TEASER -> has("teaser")
            Query.MAKING_OF -> has("making of") || has("featurette") || has("bastidores")
            Query.INTERVIEW -> listOf("entrevista", "entrevistas", "interview", "interviews").any(::has)
            Query.BEHIND_SCENES -> has("bastidores") || has("behind the scenes") || has("making of")
            Query.EXTRA -> listOf("extra", "extras", "bonus", "featurette", "deleted scenes", "cenas excluidas",
                "bloopers", "erros de gravacao", "behind the scenes", "bastidores", "making of").any(::has)
        }
    }
    private fun JsonObject.obj(n: String) = get(n)?.takeIf { it.isJsonObject }?.asJsonObject
    private fun JsonObject.str(n: String) = get(n)?.takeIf {
        it.isJsonPrimitive && it.asJsonPrimitive.isString
    }?.asString
    private fun JsonObject.bool(n: String) = get(n)?.takeIf {
        it.isJsonPrimitive && it.asJsonPrimitive.isBoolean
    }?.asBoolean
    fun ids(body: String): List<String>? {
        if (body.length > 512 * 1024) return null
        return runCatching {
            val items = JsonParser.parseString(body).asJsonObject.getAsJsonArray("items")
            require(items.size() <= 10)
            items.mapNotNull { it.takeIf { e -> e.isJsonObject }?.asJsonObject?.obj("id")
                ?.str("videoId")?.takeIf(videoId::matches) }.distinct()
        }.getOrNull()
    }
    fun details(ids: List<String>): Request? {
        if (ids.size !in 1..MAX_VIDEO_DETAILS || ids.distinct().size != ids.size || ids.any { !videoId.matches(it) }) return null
        return Request(Endpoint.VIDEOS, mapOf("part" to "snippet,contentDetails,status", "id" to ids.joinToString(",")))
    }
    fun candidates(body: String, work: Work, requestedIds: Set<String>, approvedChannels: Set<String>,
        known: List<Reference> = emptyList(), query: Query = Query.LEGACY): List<Candidate>? {
        if (body.length > 512 * 1024 || requestedIds.size !in 1..MAX_VIDEO_DETAILS ||
            (known.isEmpty() && search(work, query) == null)) return null
        return runCatching {
            val items = JsonParser.parseString(body).asJsonObject.getAsJsonArray("items")
            require(items.size() <= requestedIds.size)
            val seen = mutableSetOf<String>()
            val references = known.associateBy { it.id }
            val wanted = " " + normal(work.title) + " "
            items.mapNotNull { e ->
                val item = e.asJsonObject
                val id = requireNotNull(item.str("id"))
                require(id in requestedIds && videoId.matches(id) && seen.add(id))
                val snippet = item.obj("snippet") ?: return@mapNotNull null
                val status = item.obj("status") ?: return@mapNotNull null
                val content = item.obj("contentDetails") ?: return@mapNotNull null
                if (status.bool("embeddable") != true || status.str("privacyStatus") != "public" ||
                    status.bool("madeForKids") != false || status.str("uploadStatus") != "processed") return@mapNotNull null
                val channel = snippet.str("channelId")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                if ((approvedChannels.isNotEmpty() && channel !in approvedChannels) ||
                    snippet.str("liveBroadcastContent") != "none") return@mapNotNull null
                val rating = content.obj("contentRating")
                if (content.has("contentRating") && rating == null) return@mapNotNull null
                if (rating?.has("ytRating") == true) {
                    val ytRating = rating.str("ytRating")
                    if (ytRating != "ytUnrated") return@mapNotNull null
                }
                val region = content.obj("regionRestriction")
                if (content.has("regionRestriction") && region == null) return@mapNotNull null
                val blocked = region?.get("blocked")
                val allowed = region?.get("allowed")
                if (blocked != null && (!blocked.isJsonArray || blocked.asJsonArray.any { !it.isJsonPrimitive || !it.asJsonPrimitive.isString || it.asString == "BR" })) return@mapNotNull null
                if (allowed != null && (!allowed.isJsonArray ||
                    allowed.asJsonArray.any { !it.isJsonPrimitive || !it.asJsonPrimitive.isString } ||
                    allowed.asJsonArray.none { it.asString == "BR" })) return@mapNotNull null
                val title = snippet.str("title")?.takeIf { it.length in 1..300 } ?: return@mapNotNull null
                val normalized = " " + normal(title) + " "
                if (normalized.contains(" fan made ") || normalized.contains(" filme completo ") ||
                    normalized.contains(" full movie ") || normalized.contains(" episodio completo ") ||
                    normalized.contains(" full episode ")) return@mapNotNull null
                // Unknown year permits manual confirmation, never automatic playback.
                val years = Regex("""\b(?:18|19|20|21)\d{2}\b""")
                    .findAll(normalized.replaceFirst(wanted, " "))
                    .mapNotNull { it.value.toIntOrNull() }.toSet()
                val yearConfirmed = id in references || (work.year != 0 && years == setOf(work.year))
                if (id !in references && (!normalized.contains(wanted) || !matchesQuery(normalized, query) ||
                    (work.year != 0 && years.isNotEmpty() && work.year !in years) ||
                    (query == Query.LEGACY && !yearConfirmed))) return@mapNotNull null
                val audioMetadata = snippet.str("defaultAudioLanguage")?.lowercase(Locale.ROOT)
                val language = when {
                    audioMetadata == "pt-br" -> Language.BR_AUDIO_METADATA
                    normalized.contains(" legendado ") && !normalized.contains(" pt pt ") -> Language.SUBTITLE_LABEL_UNVERIFIED
                    else -> Language.UNKNOWN
                }
                Candidate(id, title, language, yearConfirmed,
                    normalized.contains(" dublado ") && !normalized.contains(" pt pt ") &&
                        (audioMetadata.isNullOrBlank() || audioMetadata in setOf("pt", "pt-br")))
            }.sortedWith(compareBy<Candidate> { if (query == Query.LEGACY) it.language.ordinal else it.languagePriority }
                .thenByDescending { it.yearConfirmed }
                .thenByDescending { it.dubbedHint }
                .thenByDescending { references[it.id]?.brazilianLocale == true }
                .thenBy { known.indexOfFirst { ref -> ref.id == it.id } })
        }.getOrNull()
    }
    suspend fun discover(work: Work, approvedChannels: Set<String>,
        authorized: () -> Boolean, reserve: suspend (Request) -> Boolean,
        execute: suspend (Request) -> String?): List<Candidate>? =
        discoverExcluding(work, approvedChannels, authorized, reserve, emptySet(), execute)

    suspend fun discoverExcluding(work: Work, approvedChannels: Set<String>,
        authorized: () -> Boolean, reserve: suspend (Request) -> Boolean, excludeIds: Set<String>,
        execute: suspend (Request) -> String?): List<Candidate>? {
        return discoverQuery(work, Query.LEGACY, approvedChannels, authorized, reserve, excludeIds, execute)
    }

    suspend fun discoverGeneral(work: Work, query: Query, approvedChannels: Set<String>,
        authorized: () -> Boolean, reserve: suspend (Request) -> Boolean,
        collectAllTrailerVariants: Boolean = false,
        onIncomplete: () -> Unit = {},
        execute: suspend (Request) -> String?): List<Candidate>? {
        if (!authorized()) return null
        val queries = if (query == Query.TRAILER) listOf(Query.DUBBED, Query.SUBTITLED, Query.TRAILER)
            else listOf(query)
        val found = linkedMapOf<String, Candidate>()
        for (kind in queries) {
            val result = discoverQuery(work, kind, approvedChannels, authorized, reserve, found.keys, execute)
            if (result == null) {
                if (!authorized() || found.isEmpty()) return null
                // Preserve usable partial results, without claiming the search completed.
                onIncomplete()
                break
            }
            if (!authorized()) return null
            result.forEach { found.putIfAbsent(it.id, it) }
            if (!collectAllTrailerVariants && query == Query.TRAILER && found.values.any {
                    it.canAutoPlay && (kind != Query.DUBBED || it.languagePriority <= 1)
                }) break
        }
        // Keep eligible autoplay candidates inside the bounded list. Ten language-preferred
        // but unconfirmed works must not evict a confirmed trailer found by a later query.
        // Extras remain manual selections and retain their existing language-first order.
        return found.values.sortedWith(compareByDescending<Candidate> {
            query == Query.TRAILER && it.canAutoPlay
        }.thenBy { it.languagePriority }
            .thenByDescending { it.yearConfirmed }.thenByDescending { it.dubbedHint })
            .take(if (collectAllTrailerVariants && query == Query.TRAILER) 30 else 10)
            .takeIf { authorized() }
    }

    private suspend fun discoverQuery(work: Work, query: Query, approvedChannels: Set<String>,
        authorized: () -> Boolean, reserve: suspend (Request) -> Boolean, excludeIds: Set<String>,
        execute: suspend (Request) -> String?): List<Candidate>? {
        if (!authorized()) return null
        val request = search(work, query) ?: return null
        return try {
            currentCoroutineContext().ensureActive()
            if (!reserve(request) || !authorized()) return null
            val ids = (ids(execute(request) ?: return null) ?: return null).filterNot { it in excludeIds }
            currentCoroutineContext().ensureActive()
            if (!authorized()) return null
            if (ids.isEmpty()) return emptyList()
            val detail = details(ids) ?: return null
            if (!reserve(detail) || !authorized()) return null
            val body = execute(detail) ?: return null
            currentCoroutineContext().ensureActive()
            if (!authorized()) return null
            candidates(body,work,ids.toSet(),approvedChannels, query = query)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
    }
}
