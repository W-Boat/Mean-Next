package io.github.wboat.mean.next.ai

import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

internal fun publicAssetAddress(address: InetAddress): Boolean {
    if (address.isLoopbackAddress || address.isAnyLocalAddress || address.isLinkLocalAddress ||
        address.isSiteLocalAddress || address.isMulticastAddress) return false
    val first = address.address[0].toInt() and 255
    val second = address.address[1].toInt() and 255
    if (address.address.size == 16) return first in 32..63 && !(first == 32 && second == 2)
    return first in 1..223 && !(first == 100 && second in 64..127) && !(first == 198 && second in 18..19)
}

internal fun assetUrl(value: String) = value.toHttpUrlOrNull()?.takeIf {
    it.isHttps && it.port == 443 && it.username.isEmpty() && it.password.isEmpty() &&
        it.host != "localhost" && !it.host.endsWith(".local") && !it.host.endsWith(".localhost")
}

/** No writer credentials, WebView cookies, page headers, proxy or redirects to device services. */
internal object CardResources {
    private val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).dns(object : Dns {
        override fun lookup(hostname: String): List<InetAddress> = Dns.SYSTEM.lookup(hostname)
            .filter(::publicAssetAddress).ifEmpty { throw UnknownHostException() }
    }).followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(30, TimeUnit.SECONDS).build()

    fun load(value: String): okhttp3.Response? {
        var url = assetUrl(value) ?: return null
        repeat(4) {
            // OkHttp may bypass DNS for literal addresses.
            if ((':' in url.host || url.host.all { it.isDigit() || it == '.' }) &&
                !publicAssetAddress(InetAddress.getByName(url.host))) return null
            val response = client.newCall(Request.Builder().url(url).build()).execute()
            if (response.isSuccessful) return response
            response.close()
            if (!response.isRedirect) return null
            val target = url.resolve(response.header("Location") ?: return null) ?: return null
            url = assetUrl(target.toString()) ?: return null
        }
        return null
    }
}
