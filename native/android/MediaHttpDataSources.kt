package dev.omniflow.omniflow

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Official Media3 HTTP adapter with header checks on every redirect/network hop. */
@OptIn(UnstableApi::class)
internal object MediaHttpDataSources {
    private val client = OkHttpClient.Builder()
        .cookieJar(CookieJar.NO_COOKIES)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .followSslRedirects(false)
        .build()

    fun factory(rootUrl: String, listener: TransferListener? = null): HttpDataSource.Factory {
        val scoped = client.newBuilder().addNetworkInterceptor { chain ->
            val target = chain.request().url.toString()
            val inScope = MediaSourcePolicy.sameOrigin(rootUrl, target)
            val request = chain.request().newBuilder()
                .removeHeader("Cookie").removeHeader("Authorization")
                .removeHeader("Proxy-Authorization")
            if (!inScope) {
                request.removeHeader("Referer").removeHeader("User-Agent").removeHeader("Origin")
            }
            chain.proceed(request.build())
        }.build()
        return OkHttpDataSource.Factory(scoped).apply {
            if (listener != null) setTransferListener(listener)
        }
    }
}
