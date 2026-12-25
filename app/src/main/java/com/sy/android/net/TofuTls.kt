package com.sy.android.net

import com.sy.android.proto.toHex
import okhttp3.OkHttpClient
import java.net.Proxy
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

object TofuTls {
    data class ClientBundle(
        val client: OkHttpClient,
        val capturedFingerprint: AtomicReference<String?>,
    )

    fun buildClient(pinnedSha256: String?): ClientBundle {
        val captured = AtomicReference<String?>(null)
        val expected = pinnedSha256?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

        val trustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
                if (chain.isEmpty()) throw CertificateException("Empty server certificate chain")
                val fp = MessageDigest.getInstance("SHA-256").digest(chain[0].encoded).toHex()
                captured.set(fp)
                if (expected != null && !fp.equals(expected, ignoreCase = true)) {
                    throw CertificateException("TLS certificate fingerprint mismatch! expected=$expected got=$fp")
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }

        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(null, arrayOf(trustManager), SecureRandom())

        val client = OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .connectionPool(okhttp3.ConnectionPool(1, 30, TimeUnit.SECONDS))
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .hostnameVerifier { _, _ -> true }
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS) // WebSocket handles its own ping/idle
            .writeTimeout(30, TimeUnit.SECONDS)
            .pingInterval(0, TimeUnit.SECONDS) // We send sy-proto Frame.Ping explicitly
            .build()

        return ClientBundle(client, captured)
    }

    fun normalizeWsUrl(addr: String): String {
        val trimmed = addr.trim()
        return when {
            trimmed.startsWith("wss://") || trimmed.startsWith("ws://") -> trimmed
            else -> "wss://$trimmed"
        }
    }
}
