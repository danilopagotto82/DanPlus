package com.nuvio.tv.core.ordemcerta

import android.os.SystemClock
import android.util.AtomicFile
import com.nuvio.tv.core.network.PrivateAdapterHttp
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

// A single explicit approved edition. A different hash requires a separately authorized edition.
internal object OcCompactRemoteBinding {
    // Explicit remote gate; no deployment or APK authorization is implied by this candidate.
    const val homologated = false
    const val manifestHash = "d00d8ab9728e9bdf692e45074c3ec15335662564443719c6cac527353a3abb32"
    const val sourceHash = "974d48b83138939b9e0f53bb830926f001b6bcef51b33f3783529655d9c00235"
    val origin = "https://ordem-certa-danplus-lab.danilopagotto2013.workers.dev/".toHttpUrl()
    val manifest = checkNotNull(origin.resolve(OC_COMPACT_FAMILY_PATH + "/manifest"))
    val registration = OcOAuthRegistration(
        "https://broken-cell-c67f.cloudflareaccess.com/cdn-cgi/access/oauth/authorization".toHttpUrl(),
        "https://broken-cell-c67f.cloudflareaccess.com/cdn-cgi/access/oauth/token".toHttpUrl(),
        "8f2f4eed-c832-4263-ac4b-e972ec78235a", OcNativeOAuthReturn.URI_EXACT, manifest, true
    )
}
internal class OcRemoteCompactTransport(private val dir: File) {
    internal class Edition(val editorial: OcCompactEditorial,val digest:String,val expiresAt:Long)
    internal sealed class Result {
        class Ready(val edition: Edition): Result()
        object Withdrawn: Result()
        object Unavailable: Result()
    }
    private class Cache(val manifest:ByteArray,val snapshot:ByteArray)
    // caller serializes all calls; no grant survives process death, and no cache is shown before HTTPS authorization
    private fun file(scope: String) = AtomicFile(File(dir, "oc-family-cache-" + ocCompactHash(scope.toByteArray(Charsets.UTF_8))))
    private fun <T> safe(block: () -> T): T? = try { block() } catch(c: CancellationException) { throw c } catch (_: Exception) { null }
    private fun parse(raw:ByteArray) = OcCompactManifest.read(raw,setOf(OcCompactRemoteBinding.manifestHash),privateLocal=true).also {
        require(it.source==OcCompactRemoteBinding.sourceHash && it.snapshotFile=="SNAPSHOT.json")
    }
    private fun read(f:AtomicFile):Cache? = safe {
        DataInputStream(f.openRead()).use { input ->
            require(input.readInt()==1)
            fun bytes(max:Int):ByteArray { val n=input.readInt();require(n in 1..max);return ByteArray(n).also(input::readFully) }
            val m=bytes(OC_COMPACT_MANIFEST_LIMIT);val s=bytes(OC_COMPACT_PRIVATE_SNAPSHOT_LIMIT)
            require(input.read()==-1)
            val h=parse(m);require(s.size==h.byteLength && ocCompactHash(s)==h.version)
            Cache(m,s)
        }
    }
    private fun write(f:AtomicFile,c:Cache):Boolean = safe {
        val stream=f.startWrite()
        try {
            val data=DataOutputStream(stream);data.writeInt(1);data.writeInt(c.manifest.size);data.write(c.manifest)
            data.writeInt(c.snapshot.size);data.write(c.snapshot);data.flush();f.finishWrite(stream)
        } catch(e:Exception) {f.failWrite(stream);throw e}
        read(f)?.let{it.manifest.contentEquals(c.manifest)&&it.snapshot.contentEquals(c.snapshot)}==true
    } ?: false
    private suspend fun get(grant:OcCompactOAuthGrant,url:HttpUrl,limit:Int,etag:String?=null):PrivateAdapterHttp.Bytes? {
        val builder=Request.Builder().url(url).header("Accept","application/json")
        if(etag!=null)builder.header("If-None-Match",etag)
        val req=grant.authorize(builder.build())?:return null
        return PrivateAdapterHttp.exchangeBytes(PrivateAdapterHttp.call(req),limit)
    }
    private fun deadline(grant:OcCompactOAuthGrant, response:PrivateAdapterHttp.Bytes, version:String, manifest:Boolean):Long {
        val h=response.headers
        for(key in listOf("x-oc-manifest-sha256","x-oc-snapshot","etag","x-oc-authorization-expires-ms"))
            if(h.values(key).size!=1)return 0
        if(!OcRemoteCompactPolicy.match(OcCompactRemoteBinding.manifestHash,version,h["x-oc-manifest-sha256"],h["x-oc-snapshot"],h["etag"],manifest))return 0
        val server=h["x-oc-authorization-expires-ms"]?.toLongOrNull()?:return 0
        return OcRemoteCompactPolicy.deadline(server,System.currentTimeMillis(),SystemClock.elapsedRealtime(),grant.expiresAt())
    }
    suspend fun refresh(grant:OcCompactOAuthGrant,scope:String):Result {
        if(!grant.current())return Result.Withdrawn
        if(!grant.ensureFresh())return Result.Withdrawn
        val f=file(scope);val cached=read(f)
        var conditional=cached!=null
        var retried=false
        while(true){
            if(!grant.current())return Result.Withdrawn
            val m=get(grant,OcCompactRemoteBinding.manifest,OC_COMPACT_MANIFEST_LIMIT,
                if(conditional) "\""+OcCompactRemoteBinding.manifestHash+"\"" else null)?:return Result.Unavailable
            if(OcRemoteCompactPolicy.withdraw(m.code))return Result.Withdrawn
            if(m.code==304 && cached==null && !retried){conditional=false;retried=true;continue}
            if(m.code!=200 && m.code!=304)return Result.Unavailable
            val raw=(if(m.code==304)cached?.manifest else m.body)?:return Result.Withdrawn
            val h=safe{parse(raw)}?:return Result.Withdrawn
            val until=deadline(grant,m,h.version,true)
            if(until<=SystemClock.elapsedRealtime())return Result.Withdrawn
            var expiry=until
            val snapshot=cached?.snapshot?.takeIf{it.size==h.byteLength&&ocCompactHash(it)==h.version} ?: run {
                val url=checkNotNull(OcCompactRemoteBinding.origin.resolve(OC_COMPACT_FAMILY_PATH+"/snapshot"))
                    .newBuilder().addQueryParameter("version",h.version).build()
                val s=get(grant,url,h.byteLength)?:return Result.Unavailable
                if(OcRemoteCompactPolicy.withdraw(s.code))return Result.Withdrawn
                if(OcRemoteCompactPolicy.retryManifest(s.code,retried)){conditional=false;retried=true;null}
                else {
                    if(s.code!=200)return Result.Unavailable
                    expiry=minOf(expiry,deadline(grant,s,h.version,false))
                    s.body?:return Result.Unavailable
                }
            }
            if(snapshot==null)continue
            val accepted=safe{OcCompactEditorial.read(h,snapshot)}?:return Result.Withdrawn
            currentCoroutineContext().ensureActive()
            if(!grant.current()||expiry<=SystemClock.elapsedRealtime())return Result.Withdrawn
            if(cached==null || !cached.manifest.contentEquals(raw) || !cached.snapshot.contentEquals(snapshot)){
                if(!write(f,Cache(raw,snapshot)))return Result.Unavailable
            }
            if(!grant.current()||expiry<=SystemClock.elapsedRealtime())return Result.Withdrawn
            return Result.Ready(Edition(accepted,OcCompactRemoteBinding.manifestHash,expiry))
        }
    }
}
