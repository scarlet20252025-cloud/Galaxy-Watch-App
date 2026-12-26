package com.scarlet.watchagent.network

import okhttp3.OkHttpClient
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Shared HTTPS/WSS client factory for the public relay.
 *
 * The public endpoint uses a self-signed certificate (the cert's SAN covers the
 * ECS IP, the PC hotspot IP, loopback and the LAN voice host). Trust is pinned
 * by the certificate's SHA-256 fingerprint so a valid chain/CA is not required,
 * while any other certificate is rejected. TLS still protects the bearer token
 * and conversation/audio payloads end-to-end through the FRP tunnel.
 */
object PublicNet {
    private const val CERT_SHA256 = "dd60fb755d62d0ce2c5fba5ad2a40d3e74de221331f0421e4b58a7a93545233a"

    @Volatile private var secure: OkHttpClient? = null
    @Volatile private var plain: OkHttpClient? = null

    private class PinnedTrustManager(private val sha256: String) : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            throw CertificateException("client certificates are not supported")
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            if (chain.isNullOrEmpty()) throw CertificateException("missing server certificate")
            val cert = chain[0]
            cert.checkValidity()
            val fp = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
                .joinToString("") { "%02x".format(it) }
            if (!fp.equals(sha256, ignoreCase = true)) {
                throw CertificateException("WatchAgent relay certificate mismatch")
            }
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    fun clientFor(url: String): OkHttpClient {
        val isSecure = url.startsWith("wss://", ignoreCase = true) ||
            url.startsWith("https://", ignoreCase = true)
        if (isSecure) {
            secure?.let { return it }
            synchronized(this) {
                secure?.let { return it }
                val tm = PinnedTrustManager(CERT_SHA256)
                val ctx = SSLContext.getInstance("TLS")
                ctx.init(null, arrayOf<TrustManager>(tm), SecureRandom())
                val built = OkHttpClient.Builder()
                    .sslSocketFactory(ctx.socketFactory, tm)
                    .connectTimeout(10, TimeUnit.SECONDS)
                    .readTimeout(0, TimeUnit.MILLISECONDS)
                    .pingInterval(30, TimeUnit.SECONDS)
                    .retryOnConnectionFailure(true)
                    .build()
                secure = built
                return built
            }
        }
        plain?.let { return it }
        synchronized(this) {
            plain?.let { return it }
            val built = OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .pingInterval(30, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
            plain = built
            return built
        }
    }
}
