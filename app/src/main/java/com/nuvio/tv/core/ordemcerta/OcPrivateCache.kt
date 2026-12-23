package com.nuvio.tv.core.ordemcerta

import android.content.Context
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.nuvio.tv.core.profile.ProfilePreferenceCipher
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

internal interface OcCache {
    fun read(profileId: String, query: OcQuery): OcSnapshot?
    fun write(profileId: String, query: OcQuery, snapshot: OcSnapshot)
    fun clearProfile(profileId: String)
}

internal class OcMemoryCache : OcCache {
    private val values = mutableMapOf<Pair<String, OcQuery>, OcSnapshot>()
    @Synchronized override fun read(profileId: String, query: OcQuery) = values[profileId to query]?.detached()
    @Synchronized override fun write(profileId: String, query: OcQuery, snapshot: OcSnapshot) {
        values[profileId to query] = snapshot.detached()
    }
    @Synchronized override fun clearProfile(profileId: String) {
        values.keys.removeAll { it.first == profileId }
    }
}

internal interface OcCacheCipher {
    fun seal(aad: String, plain: String): String
    fun open(aad: String, sealed: String): String
}

private const val MAX_CACHE_BYTES = 32L * 1024 * 1024
private fun ocHash(value: String) = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }

internal class OcPrivateFileCache(private val root: File, private val cipher: OcCacheCipher) : OcCache {
    private fun profile(profileId: String): File {
        require(profileId.isNotBlank())
        return File(root, ocHash(profileId))
    }
    private fun key(query: OcQuery): String = ocHash(
        query.path + "?" + query.parameters(0, 20, null).toSortedMap().entries.joinToString("&") { (k,v) -> "$k=$v" }
    )
    private fun target(profileId: String, query: OcQuery) = File(profile(profileId), key(query) + ".sealed")
    private fun aad(profileId: String, query: OcQuery) = "oc-cache-v1:" + ocHash(profileId) + ":" + key(query)
    @Synchronized override fun read(profileId: String, query: OcQuery): OcSnapshot? = runCatching {
        val file = target(profileId, query)
        if (!file.isFile || file.length() !in 1L..MAX_CACHE_BYTES) return null
        val body = JsonParser.parseString(cipher.open(aad(profileId,query), file.readText())).asJsonObject
        require(body.get("format").asInt == 1)
        val version = body.get("version").asString
        val source = body.get("sourceVersion").asString
        require(version.matches(Regex("[a-fA-F0-9]{64}")) && source.matches(Regex("[a-fA-F0-9]{64}")))
        val credit = body.getAsJsonObject("attribution")
        require(credit.get("name").asString == "TMDB")
        val items = body.getAsJsonArray("items").map { it.asJsonObject }
        require(items.size <= 100000)
        val chronology = body.get("chronology")?.takeUnless { it.isJsonNull }?.asJsonObject
        OcSnapshot(version, source, credit, items, chronology)
    }.onFailure { if (it is java.util.concurrent.CancellationException) throw it }.getOrNull()
    @Synchronized override fun write(profileId: String, query: OcQuery, snapshot: OcSnapshot) {
        val file = target(profileId, query)
        check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
        val body = JsonObject().apply {
            addProperty("format", 1); addProperty("version", snapshot.version)
            addProperty("sourceVersion", snapshot.sourceVersion)
            add("attribution", snapshot.attribution)
            add("items", com.google.gson.JsonArray().apply { snapshot.items.forEach { add(it) } })
            add("chronology", snapshot.chronology)
        }
        val bytes = cipher.seal(aad(profileId,query),body.toString()).toByteArray(Charsets.UTF_8)
        require(bytes.size.toLong() in 1L..MAX_CACHE_BYTES)
        val tmp = File.createTempFile("oc-", ".tmp", file.parentFile)
        try {
            FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
            Files.move(tmp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        } finally { tmp.delete() }
    }
    @Synchronized override fun clearProfile(profileId: String) {
        val dir = profile(profileId)
        if (dir.exists()) check(dir.deleteRecursively())
    }
}

// Deliberately not wired to any live transport or backup. Cipher binds records to profile/query.
internal fun ocAndroidPrivateCache(context: Context): OcCache {
    val cipher = ProfilePreferenceCipher("danplus.ordemcerta.cache.v1")
    return OcPrivateFileCache(File(context.noBackupFilesDir, "ordem-certa-private-v1"), object : OcCacheCipher {
        override fun seal(aad: String, plain: String) = cipher.seal(aad,plain)
        override fun open(aad: String, sealed: String) = cipher.open(aad,sealed)
    })
}
