package org.unigram.android.translation.donor.utils

import okhttp3.HttpUrl
import okhttp3.Interceptor
import java.io.IOException
import java.net.Proxy

object SecureEndpoint {
    @JvmStatic
    fun isAllowed(url: HttpUrl): Boolean {
        if (url.isHttps) return true
        val host = url.host
        return host == "::1" || host.matches(Regex("127\\.(0|[1-9][0-9]{0,2})\\.(0|[1-9][0-9]{0,2})\\.(0|[1-9][0-9]{0,2})")) &&
                host.split('.').all { it.toInt() in 0..255 }
    }

    val requestGuard = Interceptor { chain ->
        if (!isAllowed(chain.request().url)) throw IOException("AI endpoint requires HTTPS")
        chain.proceed(chain.request())
    }

    val connectionGuard = Interceptor { chain ->
        val url = chain.request().url
        if (!isAllowed(url) || !url.isHttps && chain.connection()?.route()?.proxy?.type() != Proxy.Type.DIRECT) {
            throw IOException("Local AI endpoint requires a direct loopback connection")
        }
        chain.proceed(chain.request())
    }
}
