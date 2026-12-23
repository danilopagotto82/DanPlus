package com.nuvio.tv.core.ordemcerta

import android.os.SystemClock
import com.nuvio.tv.core.network.PrivateAdapterHttp
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.Request

/** One refresh owner; persisted ciphertext consumed before exchange, no retry of uncertain requests. */
internal class OcCompactOAuthGrant(
    private val origin:HttpUrl, initial:OcOpaqueSession?, private val bound:()->Boolean,
    private val store:OcRefreshStore, private val scope:String, private val issued:Long, private val until:Long
) {
    private val mutex=Mutex()
    @Volatile private var session:OcOpaqueSession?=initial
    @Volatile private var revoked=false
    @Volatile private var refreshing=false
    private val elapsedLimit = OcGrantLease.deadline(issued, until, System.currentTimeMillis(),
        SystemClock.elapsedRealtime(), Long.MAX_VALUE)
    private fun withinLease()=SystemClock.elapsedRealtime()<elapsedLimit &&
        OcGrantLease.valid(issued,until,System.currentTimeMillis())
    fun current()=live()&&session!=null
    fun retainsRefreshOwnership()=OcGrantLease.retained(bound(),revoked,withinLease(),session!=null,refreshing)
    fun expiresAt():Long=minOf(elapsedLimit,OcGrantLease.deadline(issued,until,System.currentTimeMillis(),
        SystemClock.elapsedRealtime(),session?.expiresAt?:0L))
    private fun live()=bound()&&!revoked&&withinLease()
    @Synchronized fun revoke(){revoked=true;session=null;if(bound())store.clear()}
    @Synchronized private fun install(s:OcOpaqueSession):Boolean{
        if(!live())return false
        val refresh=s.refreshValue
        if(refresh!=null&&!store.save(scope,OcRefreshEnvelope.Record(refresh,issued,until),::live))return false
        if(!live())return false
        session=s
        return true
    }
    fun persistInitial():Boolean {
        val s=session?:return false
        if(!install(s)){revoke();return false}
        return true
    }
    private suspend fun exchange(refresh:String):OcOpaqueSession?{
        if(!live())return null
        val reg=OcCompactRemoteBinding.registration
        val form=FormBody.Builder().add("grant_type","refresh_token").add("client_id",reg.clientId)
            .add("refresh_token",refresh).add("resource",reg.resource.toString()).build()
        val response=PrivateAdapterHttp.exchange(PrivateAdapterHttp.call(Request.Builder().url(reg.tokenEndpoint)
            .header("Accept","application/json").post(form).build()),32*1024)
        return if(live()&&response?.code==200)OcOpaqueSession.fromTokenResponse(response.body,refresh)else null
    }
    suspend fun restore(record:OcRefreshEnvelope.Record):Boolean=mutex.withLock{
        if(!live()||!OcRefreshEnvelope.valid(record,System.currentTimeMillis()))return@withLock false
        val s=exchange(record.token)
        if(s==null||!install(s)){revoke();return@withLock false}
        true
    }
    suspend fun ensureFresh():Boolean=mutex.withLock{
        val s=session?:return@withLock false
        if(!live()){revoke();return@withLock false}
        if(expiresAt()-SystemClock.elapsedRealtime()>30_000L)return@withLock true
        val refresh=s.refreshValue?:run{revoke();return@withLock false}
        // Never exchange if the persisted copy cannot first be durably consumed.
        val record=store.take(scope,::live)
        if(record==null||record.token!=refresh||record.issued!=issued||record.until!=until){revoke();return@withLock false}
        refreshing=true
        session=null
        try {
            val replacement=exchange(refresh)
            if(replacement==null||!install(replacement)){revoke();return@withLock false}
            true
        } finally {
            // Cancellation/ambiguous failure is not permission to restore the consumed record.
            if(session==null)revoke()
            refreshing=false
        }
    }
    /** Exact additional read routes for the candidate bilateral edition contract.
     * Existing fixed transport continues to use authorize(), unchanged. */
    internal fun authorizeVersionedRead(request: Request): Request? {
        if (!OcCompactRemoteBinding.homologated) return null
        if (!editionHeaders(request)) return null
        val s = session ?: return null
        val u = request.url
        if (!live() || SystemClock.elapsedRealtime() >= expiresAt() || !u.isHttps ||
            u.host != origin.host || u.port != origin.port || u.username.isNotEmpty() ||
            u.password.isNotEmpty() || u.fragment != null || request.method != "GET") return null
        when (u.encodedPath) {
            OC_COMPACT_FAMILY_PATH + "/head" -> if (u.query != null) return null
            OC_COMPACT_FAMILY_PATH + "/edition-manifest",
            OC_COMPACT_FAMILY_PATH + "/edition-snapshot" ->
                if (u.querySize != 1 || u.queryParameterNames != setOf("edition") ||
                    u.queryParameter("edition")?.matches(Regex("[a-f0-9]{64}")) != true ||
                    request.headers.values("X-OC-Floor").singleOrNull()?.matches(ocCompactDigestPattern) != true) return null
            else -> return null
        }
        return s.authenticate(request.newBuilder()).build()
    }

    private fun editionHeaders(request: Request) = listOf("X-OC-Installation", "X-OC-Scope").all {
        request.headers.values(it).singleOrNull()?.matches(ocCompactDigestPattern) == true
    }

    /** Exact anchor endpoints, no generic authenticated write capability. */
    internal fun authorizeEditionAnchor(request: Request): Request? {
        if (!OcCompactRemoteBinding.homologated) return null
        val s = session ?: return null
        val u = request.url
        if (!live() || SystemClock.elapsedRealtime() >= expiresAt() || !u.isHttps ||
            u.host != origin.host || u.port != origin.port || u.username.isNotEmpty() ||
            u.password.isNotEmpty() || u.fragment != null) return null
        when (u.encodedPath) {
            OC_COMPACT_FAMILY_PATH + "/enrollment" -> {
                if (!editionHeaders(request) || u.query != null) return null
                if (request.method != "GET" && !(request.method == "POST" &&
                        request.body?.contentType()?.toString() == "text/plain; charset=utf-8" &&
                        request.body?.contentLength() == 64L)) return null
            }
            OC_COMPACT_FAMILY_PATH + "/anchor" ->
                if (request.method != "GET" || u.querySize != 2 ||
                    u.queryParameterNames != setOf("scope","installation") ||
                    !setOf("scope","installation").all { u.queryParameter(it)?.matches(Regex("[a-f0-9]{64}")) == true })
                    return null
            OC_COMPACT_FAMILY_PATH + "/anchor/commit" ->
                if (request.method != "POST" || u.query != null ||
                    request.body?.contentType()?.toString() != "text/plain; charset=utf-8" ||
                    (request.body?.contentLength() ?: -1L) !in 1L..1024L) return null
            else -> return null
        }
        return s.authenticate(request.newBuilder()).build()
    }

    internal fun authorizeFamilyCatalog(request: Request): Request? {
        if (!OcCompactRemoteBinding.homologated || !ocFamilyCatalogUrl(request.url, origin) ||
            request.method != "GET" || !live() || SystemClock.elapsedRealtime() >= expiresAt()) return null
        val s = session ?: return null
        return s.authenticate(request.newBuilder()).build()
    }

    fun authorize(request:Request):Request? {
        val s=session?:return null;val u=request.url
        if(!live()||SystemClock.elapsedRealtime()>=expiresAt()||!u.isHttps||u.host!=origin.host||u.port!=origin.port||
            u.username.isNotEmpty()||u.password.isNotEmpty()||u.fragment!=null||request.method !in setOf("GET","HEAD"))return null
        when(u.encodedPath){
            OC_COMPACT_FAMILY_PATH+"/manifest" -> if(u.query!=null)return null
            OC_COMPACT_FAMILY_PATH+"/snapshot" -> if(u.querySize!=1||u.queryParameterNames!=setOf("version")||
                u.queryParameter("version")?.matches(Regex("[a-f0-9]{64}"))!=true)return null
            else -> return null
        }
        return s.authenticate(request.newBuilder()).build()
    }
}
