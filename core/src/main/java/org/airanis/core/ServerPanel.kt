package org.airanis.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.URI

/**
 * A tab of Settings that the server describes (AiranisConfig.settingsTab): the options of one installation, written
 * on the server without changing the app. GET <path> returns a panel:
 *
 *     {"sections": [{"title": "…", "text": "…", "rows": [row, …]}], "refresh": 3}
 *     row: {"id", "title", "subtitle", "state": ""|"busy"|"ok"|"error",
 *           "action": {"label", "post": "load/x", "confirm": "…"},     POSTed, relative to <path>; then read again
 *           "choice": {"value", "post": "model", "options": [{"id", "label"}]},   a menu: {"value": id} POSTed the same way
 *           "wake": {"mac": "AA:BB:…", "lan": ["192.168.1.255", …]}}  Wake-on-LAN sent by the phone
 *
 * "refresh": seconds before reading it again while the tab is open (0: not). The last panel is kept on the phone,
 * so a "wake" row works when the server sleeps.
 *
 * A row with a "state" shows a status dot: ok (green), busy (amber), error (red), "" (grey: asleep, unknown). A "wake"
 * row always has one, kept by the phone: green when the server answers, amber while it wakes, red when it did not
 * within 3 minutes, grey when it does not answer. Rows of a panel kept from before show no state.
 */
object ServerPanel {
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("airanis_server_panel", Context.MODE_PRIVATE)

    fun cached(c: Context): JSONObject? = prefs(c).getString("panel", null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    /** Blocking: reads the panel and keeps it. */
    fun load(c: Context): JSONObject {
        val path = Airanis.config.settingsTab?.path ?: error("no server settings")
        return Gateway.json(Gateway.request(path)).also { prefs(c).edit().putString("panel", it.toString()).apply() }
    }

    /** Blocking: POSTs an action of the panel (its path is relative to the panel's). */
    fun act(post: String, body: JSONObject = JSONObject()) {
        val base = Airanis.config.settingsTab?.path ?: return
        val path = if (post.startsWith("/")) post else URI("http://x" + base).resolve(post).path
        Gateway.json(Gateway.request(path).post(Gateway.body(body)))
    }
}

/**
 * Wake-on-LAN: the magic packet for [mac], three times on ports 9 and 7, to the [lan] addresses over Wi-Fi, and to the
 * public address of the gateway over every network outside a VPN (a box that relays Wake-on-LAN passes it on: then
 * it also works away from home). Blocking; false when nothing could be sent.
 */
object ServerWake {
    fun send(c: Context, mac: String, lan: List<String>): Boolean {
        val bytes = mac.split(':', '-').mapNotNull { it.toIntOrNull(16)?.toByte() }
        if (bytes.size != 6) return false
        val packet = ByteArray(6) { 0xFF.toByte() } + List(16) { bytes }.flatten()
        val cm = c.getSystemService(ConnectivityManager::class.java) ?: return false
        val host = runCatching { URI(Airanis.config.gatewayUrl).host }.getOrNull()
        var sent = false
        @Suppress("DEPRECATION")
        for (n in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(n) ?: continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) continue
            val targets = mutableListOf<InetAddress>()
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) lan.forEach { a -> runCatching { targets += InetAddress.getByName(a) } }
            if (host != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
                runCatching { targets += n.getAllByName(host).filter { it.address.size == 4 } }
            if (targets.isNotEmpty() && sendOn(n, targets, packet)) sent = true
        }
        return sent
    }

    private fun sendOn(n: Network, targets: List<InetAddress>, data: ByteArray): Boolean {
        var sent = false
        runCatching {
            DatagramSocket().use { socket ->
                n.bindSocket(socket)
                socket.broadcast = true
                repeat(3) {
                    for (t in targets) for (port in intArrayOf(9, 7)) runCatching { socket.send(DatagramPacket(data, data.size, t, port)); sent = true }
                    Thread.sleep(200)
                }
            }
        }
        return sent
    }
}
