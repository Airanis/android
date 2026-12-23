package org.airanis.example

import androidx.test.core.app.ApplicationProvider
import org.airanis.core.Airanis
import org.airanis.core.AiranisConfig
import org.airanis.core.CloudApi
import org.airanis.core.Gateway
import org.airanis.core.ServerConfig
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ServerConfigTest {
    @org.junit.Before fun fresh() { app.getSharedPreferences("airanis_server", 0).edit().clear().commit() }
    @org.junit.After fun back() { Airanis.reconfigure(generic.copy(gatewayUrl = "https://api.example.org")) }

    private val app = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val generic = AiranisConfig(gatewayUrl = "", oidcIssuer = "", oidcClientId = "airanis-android", redirectUri = "x://oauth2redirect")

    @Test fun addresses() {
        assertEquals("https://ai.example.org", ServerConfig.normalize(" ai.example.org/ "))
        assertEquals("https://ai.example.org/airanis", ServerConfig.normalize("https://ai.example.org/airanis/"))
        assertNull(ServerConfig.normalize("ftp://ai.example.org"))
        assertNull(ServerConfig.normalize("http://ai.example.org"))
        assertTrue(ServerConfig.sameDomain("api.example.org", "auth.example.org"))
        assertTrue(!ServerConfig.sameDomain("evil.example.net", "auth.example.org"))
        assertNull(ServerConfig.normalize(""))
    }

    @Test fun builtForOneServerIgnoresTheChoice() {
        val fixed = generic.copy(gatewayUrl = "https://api.example.org")
        assertEquals(fixed, ServerConfig.apply(app, fixed))
    }

    @Test fun withoutAServerEverythingIsLocal() {
        Airanis.init(app, ServerConfig.apply(app, generic))
        assertTrue(Airanis.needsServer)
        assertTrue(runCatching { Gateway.json(Gateway.request("/x")) }.exceptionOrNull() is java.io.IOException)
        ServerConfig.saveLocal(app)
        assertTrue(Airanis.config.local && Airanis.config.serverChoice && !Airanis.needsServer)
        val again = ServerConfig.apply(app, generic)                    // the next start
        assertTrue(again.local && again.serverChoice && again.gatewayUrl.isEmpty())
        assertTrue(!ServerConfig.refresh(app))
        val fixed = generic.copy(gatewayUrl = "https://api.example.org")
        assertEquals(fixed, ServerConfig.apply(app, fixed))
        val j = JSONObject("""{"airanis":1,"oidc":{"issuer":"https://auth.example.org","client_id":"phone"}}""")
        Airanis.reconfigure(generic)
        ServerConfig.save(app, ServerConfig.Found("https://ai.example.org", j))
        assertTrue(!ServerConfig.apply(app, generic).local && !Airanis.config.local)
    }

    @Test fun plainHttpStaysAtHomeAndNeverCarriesTheSignIn() {
        for (u in listOf("http://192.168.1.20:11434/v1", "http://localhost:11434/v1", "http://nas:11434/v1", "http://nas.local/v1", "http://100.70.1.2/v1", "http://[fd00::1]/v1"))
            assertTrue(u, CloudApi.homeHttp(u))
        for (u in listOf("http://api.example.org/v1", "http://8.8.8.8/v1", "http://10.0.0.1.example.org/v1", "https://192.168.1.20/v1", "http://[2001:4860:4860::8888]/v1", "http://"))
            assertTrue(u, !CloudApi.homeHttp(u))
        val e = runCatching { Gateway.httpsOnly(okhttp3.OkHttpClient.Builder()).build()
            .newCall(okhttp3.Request.Builder().url("http://127.0.0.1:9/").build()).execute() }.exceptionOrNull()
        assertTrue("$e", e is java.net.UnknownServiceException)
    }

    @Test fun genericAppSignsInWithThePublicPartOnly() {
        Airanis.init(app, ServerConfig.apply(app, generic))
        assertTrue(Airanis.needsServer && Airanis.config.serverChoice)
        val j = JSONObject("""{"airanis":1,"oidc":{"issuer":"https://auth.example.org/","client_id":"phone"}}""")
        ServerConfig.save(app, ServerConfig.Found("https://ai.example.org", j))
        val c = ServerConfig.apply(app, generic)
        assertEquals("https://ai.example.org", c.gatewayUrl)
        assertEquals("https://auth.example.org", c.oidcIssuer)
        assertEquals("phone", c.oidcClientId)
        assertEquals("chat", c.memoryName)          // the rest waits for the sign-in (/app/config)
        assertEquals("", c.updatesPath)
        assertTrue(!Airanis.needsServer)
        assertTrue(!ServerConfig.refresh(app))      // not signed in: nothing asked
    }
}
