package com.nuvio.tv.core.network

import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** Dedicated transport for the protected metadata adapters. No shared session or interceptors. */
internal object PrivateAdapterHttp {
    private class Exchange {
        val sent = AtomicBoolean()
    }

    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(10, TimeUnit.SECONDS)
        .addNetworkInterceptor { chain ->
            // OkHttp can internally follow up on some HTTP responses even with retries disabled.
            val exchange = checkNotNull(chain.request().tag(Exchange::class.java))
            if (!exchange.sent.compareAndSet(false, true)) throw IOException("Repeated exchange")
            chain.proceed(chain.request())
        }
        .build()

    fun call(request: Request): Call {
        require(request.url.isHttps)
        return client.newCall(request.newBuilder().tag(Exchange::class.java, Exchange()).build())
    }

    internal class Result(val code: Int, val headers: Headers, val body: String?)
    internal class Bytes(val code: Int, val headers: Headers, val body: ByteArray?)

    suspend fun exchange(call: Call, limit: Int, errorJsonLimit: Int = 0): Result? =
        exchangeBytes(call, limit, errorJsonLimit)?.let { Result(it.code, it.headers, it.body?.toString(Charsets.UTF_8)) }

    suspend fun exchangeBytes(call: Call, limit: Int, errorJsonLimit: Int = 0): Bytes? = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = continuation.resume(null)
            override fun onResponse(call: Call, response: Response) {
                val result = response.use {
                    val body = try {
                        val maxBytes = if (it.code == 200) limit
                            else if (it.code in 400..499) minOf(limit,errorJsonLimit.coerceIn(0,8192)) else 0
                        it.body?.takeIf { data ->
                            val media = data.contentType()
                            maxBytes > 0 && media != null && media.type == "application" && media.subtype == "json" &&
                                data.contentLength() <= maxBytes
                        }?.source()?.let { source ->
                            if (source.request(maxBytes.toLong() + 1)) null else source.readByteArray()
                        }
                    } catch (_: IOException) {
                        null
                    }
                    Bytes(it.code, it.headers, body)
                }
                continuation.resume(result)
            }
        })
    }
}
