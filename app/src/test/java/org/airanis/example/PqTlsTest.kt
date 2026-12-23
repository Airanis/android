package org.airanis.example

import okhttp3.OkHttpClient
import okhttp3.Request
import org.airanis.core.PqTls
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The post-quantum client against real servers (network): PQ_OK_HOST answers (it offers X25519MLKEM768), PQ_NO_HOST
 * is refused at the handshake. PQ_OK_HOST=example.org PQ_NO_HOST=github.com bash gradlew :app:testDebugUnitTest --tests '*PqTls*'
 */
@RunWith(RobolectricTestRunner::class)
class PqTlsTest {
    private val client = PqTls.client(OkHttpClient())

    @Test fun offersHybridOnly() {
        val ok = System.getenv("PQ_OK_HOST").orEmpty()
        val no = System.getenv("PQ_NO_HOST").orEmpty()
        assumeTrue(ok.isNotBlank() || no.isNotBlank())
        if (ok.isNotBlank()) for (host in ok.split(',')) client.newCall(Request.Builder().url("https://$host/").head().build()).execute().use { r ->
            assertTrue("$host: ${r.code}", r.code in 100..599)
        }
        if (no.isNotBlank()) {
            val refused = runCatching { client.newCall(Request.Builder().url("https://$no/").head().build()).execute().close() }
            assertTrue("$no should be refused: $refused", refused.exceptionOrNull().let {
                it is javax.net.ssl.SSLException || it?.javaClass?.name.orEmpty().startsWith("org.bouncycastle.tls.") })
        }
    }
}
