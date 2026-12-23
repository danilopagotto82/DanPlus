package com.nuvio.tv.data.trailer

import android.content.Context
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class OfficialYoutubeOutcome {
    CONNECTED, DAILY_QUOTA, RATE_LIMIT, INVALID_KEY, API_DISABLED, RESTRICTION,
    FORBIDDEN, NETWORK, SERVICE, BAD_RESPONSE, LOCAL_LIMIT, STORAGE_ERROR
}
internal data class OfficialYoutubeDiagnostic(
    val outcome: OfficialYoutubeOutcome, val http: Int, val atMs: Long
)
internal data class OfficialYoutubeBucket(
    val used: Int, val limit: Int, val resetAtMs: Long, val blockedUntilMs: Long,
    val last: OfficialYoutubeDiagnostic?
)
internal data class OfficialYoutubeUsage(val searches: OfficialYoutubeBucket, val details: OfficialYoutubeBucket)

/** Installation-local counts, not the Google project balance. Default official limits.
 * Retain old counted calls during migration, do not reset on app restart or profile change. */
internal object OfficialTrailerQuota {
    internal const val SEARCH_LIMIT = 100
    internal const val DETAILS_LIMIT = 10_000
    private const val PREFS = "official_trailer_local_quota_v1"
    private val lock = Any()
    private val pacific = TimeZone.getTimeZone("America/Los_Angeles")
    fun day(nowMs: Long): String {
        val cal = Calendar.getInstance(pacific).apply { timeInMillis = nowMs }
        return String.format(Locale.US,"%04d-%02d-%02d",cal.get(Calendar.YEAR),cal.get(Calendar.MONTH)+1,cal.get(Calendar.DAY_OF_MONTH))
    }
    fun resetAt(nowMs: Long): Long = Calendar.getInstance(pacific).apply {
        timeInMillis = nowMs
        set(Calendar.HOUR_OF_DAY,0); set(Calendar.MINUTE,0); set(Calendar.SECOND,0); set(Calendar.MILLISECOND,0)
        add(Calendar.DAY_OF_MONTH,1)
    }.timeInMillis
    internal fun count(record: String, nowMs: Long, limit: Int): Int? {
        if (nowMs < 0 || limit !in 1..DETAILS_LIMIT || record.length > 1024) return null
        if (record.isEmpty()) return 0
        if (record.startsWith("v2|")) {
            val fields = record.split('|')
            if (fields.size != 4 || !fields[1].matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}"))) return null
            val stored = fields[2].toIntOrNull()?.takeIf { it in 0..limit } ?: return null
            val previous = fields[3].toLongOrNull()?.takeIf { it in 0..nowMs } ?: return null
            if (day(previous) != fields[1]) return null
            val today = day(nowMs)
            return when {
                fields[1] > today -> null
                fields[1] == today -> stored
                else -> 0
            }
        }
        // Legacy rolling-window record; count every prior attempt on the current official day.
        val timestamps = record.split(',').map { it.toLongOrNull()?.takeIf { t -> t in 0..nowMs } ?: return null }
        return timestamps.count { day(it) == day(nowMs) }.takeIf { it <= limit }
    }
    internal fun nextReservation(record: String, nowMs: Long, limit: Int): String? {
        val used = count(record,nowMs,limit) ?: return null
        if (used >= limit) return null
        return "v2|"+day(nowMs)+"|"+(used+1)+"|"+nowMs
    }
    private fun limit(endpoint: OfficialTrailerDiscovery.Endpoint) = when(endpoint) {
        OfficialTrailerDiscovery.Endpoint.SEARCH -> SEARCH_LIMIT
        OfficialTrailerDiscovery.Endpoint.VIDEOS -> DETAILS_LIMIT
    }
    private fun diagKey(endpoint: OfficialTrailerDiscovery.Endpoint) = "diag_"+endpoint.name
    private fun blockKey(endpoint: OfficialTrailerDiscovery.Endpoint) = "blocked_"+endpoint.name
    private fun last(prefs: android.content.SharedPreferences, endpoint: OfficialTrailerDiscovery.Endpoint): OfficialYoutubeDiagnostic? =
        runCatching {
            val parts = prefs.getString(diagKey(endpoint),"").orEmpty().split('|')
            if (parts.size != 3) null else OfficialYoutubeDiagnostic(
                OfficialYoutubeOutcome.valueOf(parts[0]),parts[1].toInt(),parts[2].toLong())
        }.getOrNull()
    private fun writeDiagnostic(prefs: android.content.SharedPreferences, endpoint: OfficialTrailerDiscovery.Endpoint,
        outcome: OfficialYoutubeOutcome, http: Int, atMs: Long, blockedUntil: Long = 0L) {
        val edit = prefs.edit().putString(diagKey(endpoint),outcome.name+"|"+http+"|"+atMs)
        if (blockedUntil > atMs) edit.putLong(blockKey(endpoint),blockedUntil)
        edit.commit()
    }
    suspend fun reserve(context: Context, request: OfficialTrailerDiscovery.Request): Boolean = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val prefs = context.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            val endpoint = request.endpoint
            if (prefs.getLong(blockKey(endpoint),0L) > now) return@synchronized false
            val record = prefs.getString(request.path,"") ?: return@synchronized false
            val used = count(record,now,limit(endpoint))
            if (used == null) {
                writeDiagnostic(prefs,endpoint,OfficialYoutubeOutcome.STORAGE_ERROR,0,now);return@synchronized false
            }
            val next = nextReservation(record,now,limit(endpoint))
            if (next == null) {
                writeDiagnostic(prefs,endpoint,OfficialYoutubeOutcome.LOCAL_LIMIT,0,now,resetAt(now))
                return@synchronized false
            }
            prefs.edit().putString(request.path,next).commit()
        }
    }
    suspend fun record(context: Context, endpoint: OfficialTrailerDiscovery.Endpoint,
        outcome: OfficialYoutubeOutcome, http: Int, retryAfterSeconds: Long? = null) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val prefs = context.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            val until = when(outcome) {
                OfficialYoutubeOutcome.DAILY_QUOTA -> resetAt(now)
                OfficialYoutubeOutcome.RATE_LIMIT -> now + (retryAfterSeconds ?: 60L).coerceIn(1L,86_400L)*1000L
                else -> 0L
            }
            writeDiagnostic(prefs,endpoint,outcome,http,now,until)
        }
    }
    suspend fun snapshot(context: Context): OfficialYoutubeUsage = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val prefs = context.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            fun bucket(endpoint: OfficialTrailerDiscovery.Endpoint): OfficialYoutubeBucket {
                val max = limit(endpoint)
                val used = count(prefs.getString(endpoint.path,"").orEmpty(),now,max)
                val reset = resetAt(now)
                val previous = last(prefs,endpoint)
                val blocked = prefs.getLong(blockKey(endpoint),0L).takeIf { it > now } ?: 0L
                return OfficialYoutubeBucket(used ?: max,max,reset,
                    if (used == max || used == null) maxOf(blocked,reset) else blocked,
                    if (used == null) OfficialYoutubeDiagnostic(OfficialYoutubeOutcome.STORAGE_ERROR,0,now) else previous)
            }
            OfficialYoutubeUsage(bucket(OfficialTrailerDiscovery.Endpoint.SEARCH),bucket(OfficialTrailerDiscovery.Endpoint.VIDEOS))
        }
    }
}
