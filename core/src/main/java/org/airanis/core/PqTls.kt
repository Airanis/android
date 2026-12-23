package org.airanis.core

import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.TlsVersion
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.jsse.BCSSLSocket
import org.bouncycastle.jsse.provider.BouncyCastleJsseProvider
import org.bouncycastle.tls.AlertDescription
import org.bouncycastle.tls.NamedGroup
import org.bouncycastle.tls.TlsFatalAlert
import org.bouncycastle.tls.crypto.TlsECConfig
import org.bouncycastle.tls.crypto.TlsECDomain
import org.bouncycastle.tls.crypto.TlsAgreement
import org.bouncycastle.tls.crypto.TlsSecret
import org.bouncycastle.tls.crypto.impl.jcajce.JcaTlsCrypto
import org.bouncycastle.tls.crypto.impl.jcajce.JcaTlsCryptoProvider
import java.net.InetAddress
import java.net.Socket
import java.security.KeyStore
import java.security.SecureRandom
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * HTTPS whose key exchange resists a quantum computer: TLS 1.3 with the hybrid X25519MLKEM768 group (ML-KEM-768 and
 * X25519 together: as strong as the stronger of the two), through Bouncy Castle's TLS, whatever Android's own TLS
 * offers. secp256r1 is listed too, after it, because Go servers (Caddy) with a P-256 certificate refuse a client
 * that does not name its curve; but a server that then CHOOSES secp256r1 for the exchange (a HelloRetryRequest, as
 * github.com does) is refused before anything is sent: the crypto below never computes a classical exchange.
 * Certificates are checked against the phone's trusted authorities, the host name by OkHttp, as usual.
 * Used for the model's API in local mode (LocalLlm) when Settings › Post-quantum encryption is on (the default).
 */
object PqTls {
    const val GROUP = "X25519MLKEM768"
    /** Named only so that a P-256 certificate is accepted; never used for the exchange (ClassicalRefused). */
    private const val CERT_CURVE = "secp256r1"

    private val trust: X509TrustManager by lazy {
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(null as KeyStore?) }
            .trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    private val factory: SSLSocketFactory by lazy {
        val jsse = BouncyCastleJsseProvider(false, PqOnlyCrypto())
        val ctx = SSLContext.getInstance("TLSv1.3", jsse)
        ctx.init(null, arrayOf(trust), SecureRandom())
        GroupsFactory(ctx.socketFactory)
    }

    /** [base] with this TLS (HTTP/1.1: Android's ALPN hooks do not apply to these sockets). */
    fun client(base: OkHttpClient): OkHttpClient = base.newBuilder()
        .sslSocketFactory(factory, trust)
        .connectionSpecs(listOf(ConnectionSpec.Builder(ConnectionSpec.RESTRICTED_TLS).tlsVersions(TlsVersion.TLS_1_3).build()))
        .protocols(listOf(Protocol.HTTP_1_1))
        .build()

    /** Bouncy Castle's crypto, except that a key exchange on a classical curve alone never completes: its share may
     *  be prepared in the ClientHello, but working out the secret with it (the server chose it) is refused. The
     *  hybrid group computes its X25519 part with x25519, which stays allowed. */
    private class PqOnlyCrypto : JcaTlsCryptoProvider() {
        init { setProvider(BouncyCastleProvider()) }
        override fun create(keyRandom: SecureRandom, nonceRandom: SecureRandom): JcaTlsCrypto =
            object : JcaTlsCrypto(helper, keyRandom, nonceRandom) {
                override fun createECDomain(ecConfig: TlsECConfig): TlsECDomain {
                    val domain = super.createECDomain(ecConfig)
                    if (ecConfig.namedGroup == NamedGroup.x25519) return domain
                    val name = NamedGroup.getName(ecConfig.namedGroup)
                    return TlsECDomain {
                        val inner = domain.createECDH()
                        object : TlsAgreement by inner {
                            override fun calculateSecret(): TlsSecret =
                                throw TlsFatalAlert(AlertDescription.insufficient_security, "classical key exchange refused ($name)")
                        }
                    }
                }
            }
    }

    /** Each socket offers the hybrid group, and the certificate's curve after it. */
    private class GroupsFactory(private val inner: SSLSocketFactory) : SSLSocketFactory() {
        private fun pq(s: Socket): Socket {
            (s as? BCSSLSocket)?.let { b -> b.parameters = b.parameters.apply { namedGroups = arrayOf(GROUP, CERT_CURVE) } }
                ?: error("not a Bouncy Castle socket")
            return s
        }
        override fun getDefaultCipherSuites(): Array<String> = inner.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = inner.supportedCipherSuites
        override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean) = pq(inner.createSocket(s, host, port, autoClose))
        override fun createSocket(host: String, port: Int) = pq(inner.createSocket(host, port))
        override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int) = pq(inner.createSocket(host, port, local, localPort))
        override fun createSocket(host: InetAddress, port: Int) = pq(inner.createSocket(host, port))
        override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int) = pq(inner.createSocket(host, port, local, localPort))
        override fun createSocket(): Socket = pq(inner.createSocket())
    }
}
