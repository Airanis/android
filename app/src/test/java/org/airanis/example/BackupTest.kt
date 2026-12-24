package org.airanis.example

import org.airanis.core.Airanis
import org.airanis.core.ApiError
import org.airanis.core.Backup
import org.airanis.core.CloudApi
import org.airanis.core.Conversation
import org.airanis.core.ConversationStore
import org.airanis.core.Files
import org.airanis.core.HomeWidgets
import org.airanis.core.LocalLlm
import org.airanis.core.LocalMemory
import org.airanis.core.LocalModel
import org.airanis.core.Message
import org.airanis.core.Task
import org.airanis.core.TaskStore
import org.airanis.core.Vault
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Local mode's backup and vault: everything comes back, and nothing is lost by a wrong password or a damaged file. */
@RunWith(RobolectricTestRunner::class)
class BackupTest {
    private val c get() = Airanis.context

    @Before fun setUp() { Airanis.reconfigure(Airanis.config.copy(gatewayUrl = "", local = true)); LocalMemory.clear() }
    @After fun tearDown() { Vault.close(); Airanis.reconfigure(Airanis.config.copy(local = false)) }

    private fun make(password: String) = ByteArrayOutputStream().also { Backup.write(c, it, password, rounds = 1000) }.toByteArray()
    private fun error(block: () -> Unit): Throwable { try { block() } catch (e: Throwable) { return e }; throw AssertionError("nothing refused") }

    @Test fun everythingComesBack() {
        TaskStore(c).save(Task(title = "Buy bread"))
        val picture = File(c.filesDir, "chat-media/x/pic.jpg").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(3_000_000) { (it * 31).toByte() }) }
        ConversationStore(c).save(Conversation(title = "Trip", messages = listOf(Message("user", "Look, été"))))
        LocalMemory.remember("chat", "Likes hiking")
        CloudApi.setUrl(c, "https://api.example.org/v1")
        c.getSharedPreferences("airanis_cloud", 0).edit().putString("key", "kv1:sealed-here").commit()
        HomeWidgets.offer(c, JSONObject().put("title", "Day").put("blocks", JSONArray().put(JSONObject().put("type", "tasks"))))
        val file = make("a long password")
        assertFalse(String(file, Charsets.ISO_8859_1).contains("Buy bread"))
        val bytes = picture.readBytes()

        // Another state, then back.
        picture.delete(); LocalMemory.clear(); LocalMemory.remember("chat", "Newer")
        TaskStore(c).list().forEach { TaskStore(c).delete(it.id) }; TaskStore(c).save(Task(title = "Later"))
        CloudApi.setUrl(c, "https://other.example.org"); HomeWidgets.list(c).forEach { HomeWidgets.delete(c, it.id) }
        c.getSharedPreferences("airanis_cloud", 0).edit().putString("key", "kv1:this-phone").commit()

        assertTrue(error { Backup.restore(c, file.inputStream(), "a wrong password") } is Backup.WrongPassword)
        assertTrue(error { Backup.restore(c, "hello".byteInputStream(), "x") } is Backup.NotABackup)
        for (bad in listOf(file.copyOf(file.size - 1), file.copyOf(file.size / 2), file.copyOf().also { it[file.size / 2] = (it[file.size / 2] + 1).toByte() }, file.copyOf(29)))
            assertTrue(error { Backup.restore(c, bad.inputStream(), "a long password") } is Backup.WrongPassword)
        assertEquals(listOf("Later"), TaskStore(c).list().map { it.title })
        assertEquals(listOf("Newer"), LocalMemory.items("chat").map { it.text })

        Backup.restore(c, file.inputStream(), "a long password")
        assertEquals(listOf("Buy bread"), TaskStore(c).list().map { it.title })
        assertEquals(listOf("Likes hiking"), LocalMemory.items("chat").map { it.text })
        assertArrayEquals(bytes, picture.readBytes())
        assertEquals("Look, été", ConversationStore(c).list().single { it.title == "Trip" }.messages.single().content)
        assertEquals("https://api.example.org/v1", CloudApi.url(c))
        assertEquals("the key stays this phone's", "kv1:this-phone", c.getSharedPreferences("airanis_cloud", 0).getString("key", ""))
        assertEquals("Day", HomeWidgets.list(c).single().title)
        assertTrue(c.filesDir.listFiles()!!.none { it.name.startsWith("restore.") })
    }

    @Test fun aCutRestoreIsUndone() {
        TaskStore(c).save(Task(title = "Mine"))
        val dir = File(c.filesDir, "task"); assertTrue(dir.isDirectory)
        // Switched off once the files were aside and the new ones partly there.
        val old = File(c.filesDir, "restore.old").apply { mkdirs() }
        assertTrue(dir.renameTo(File(old, "task"))); dir.mkdirs(); File(dir, "half.json").writeText("{}")
        Backup.recover(c)
        assertEquals(listOf("Mine"), TaskStore(c).list().map { it.title }); assertFalse(old.exists())
    }

    @Test fun picturesAreFoundUnderAnotherFolder() {
        val file = "chat-media/x/p.jpg"
        ConversationStore(c).save(Conversation(title = "Pic", messages = listOf(Message("user", "p", media = listOf(File(c.filesDir, file).path)))))
        val made = make("password")
        // As if made on a phone whose folder is another: the same backup, its paths changed.
        val f = c.filesDir.walkTopDown().first { it.path.contains("/conversations/") && it.extension == "json" }
        assertTrue(f.readText().contains("chat-media"))
        Backup.restore(c, made.inputStream(), "password")
        val moved = Backup::class.java.getDeclaredMethod("moved", File::class.java, String::class.java, String::class.java).apply { isAccessible = true }
        moved.invoke(Backup, c.filesDir, c.filesDir.path, "/data/user/10/app/files")
        assertEquals("/data/user/10/app/files/$file", JSONObject(f.readText()).getJSONArray("messages").getJSONObject(0).getJSONArray("media").getString(0))
    }

    @Test fun vault() {
        assertFalse(Vault.state().exists)
        assertEquals(409, (error { Vault.add(Files.Picked("a.txt", "text/plain", "x".toByteArray())) } as ApiError).status)
        val recovery = Vault.create("secret-code")
        Vault.add(Files.Picked("Passport.txt", "text/plain", "number 12".toByteArray()), "android")
        Vault.close()
        assertTrue(Vault.state().exists); assertFalse(Vault.state().open)
        Vault.add(Files.Picked("Closed.txt", "text/plain", ByteArray(0)), "chat")            // goes in while closed
        assertEquals(401, (error { Vault.list() } as ApiError).status)
        assertEquals(403, (error { Vault.open("wrong-code") } as ApiError).status)
        assertTrue(File(c.filesDir, "vault").walkTopDown().filter { it.isFile }.none { f -> String(f.readBytes(), Charsets.ISO_8859_1).let { "Passport" in it || "number 12" in it } })
        Vault.open("secret-code")
        assertEquals(setOf("Passport.txt", "Closed.txt"), Vault.list().map { it.name }.toSet())
        Vault.changeCode("another-code"); Vault.close()
        assertEquals(403, (error { Vault.open("secret-code") } as ApiError).status)
        // In a backup, still under its own code; opened by the recovery key, however it is typed.
        val made = make("password"); Vault.open("another-code"); Vault.destroy(); assertFalse(Vault.state().exists)
        Backup.restore(c, made.inputStream(), "password")
        Vault.open(recovery = recovery.lowercase().replace("-", " "))
        val i = Vault.list().single { it.name == "Passport.txt" }
        assertEquals("number 12", String(Vault.get(i.id)))
        Vault.delete(i.id); assertEquals(1, Vault.list().size)
        Vault.destroy()
    }

    @Test fun mobileDataOnlyWhenAgreedTo() {
        val net = org.robolectric.Shadows.shadowOf(c.getSystemService(android.net.ConnectivityManager::class.java))
        val a = org.robolectric.Robolectric.buildActivity(org.airanis.core.ui.SettingsActivity::class.java).setup().get()
        val choice = LocalModel.CHOICES.first()
        val ask = a.javaClass.getDeclaredMethod("getModel", LocalModel.Choice::class.java).apply { isAccessible = true }
        org.robolectric.shadows.ShadowStatFs.registerStats(LocalModel.file(c).parentFile!!, 10_000_000, 10_000_000, 10_000_000)
        fun dialog(): androidx.appcompat.app.AlertDialog { ask.invoke(a, choice); org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            return org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog }
        fun press(d: androidx.appcompat.app.AlertDialog, b: Int) { d.getButton(b).performClick(); org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle() }
        net.setActiveNetworkInfo(org.robolectric.shadows.ShadowNetworkInfo.newInstance(android.net.NetworkInfo.DetailedState.CONNECTED, android.net.ConnectivityManager.TYPE_MOBILE, 0, true, android.net.NetworkInfo.State.CONNECTED))
        assertTrue(LocalModel.metered(c))
        val none = dialog()
        assertTrue(none.findViewById<android.widget.TextView>(android.R.id.message)!!.text.contains("mobile data"))
        press(none, android.content.DialogInterface.BUTTON_NEGATIVE); assertEquals(null, LocalModel.progress(c))
        press(dialog(), android.content.DialogInterface.BUTTON_POSITIVE); assertFalse(LocalModel.mobile(c)); assertTrue(LocalModel.progress(c) != null)
        LocalModel.cancel(c)
        press(dialog(), android.content.DialogInterface.BUTTON_NEUTRAL); assertTrue(LocalModel.mobile(c)); assertTrue(LocalModel.progress(c) != null)
        LocalModel.cancel(c)
        // On Wi-Fi: no such choice.
        net.setActiveNetworkInfo(org.robolectric.shadows.ShadowNetworkInfo.newInstance(android.net.NetworkInfo.DetailedState.CONNECTED, android.net.ConnectivityManager.TYPE_WIFI, 0, true, android.net.NetworkInfo.State.CONNECTED))
        val wifi = dialog()
        assertEquals(android.view.View.GONE, wifi.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).visibility)
        press(wifi, android.content.DialogInterface.BUTTON_POSITIVE); assertFalse(LocalModel.mobile(c)); LocalModel.cancel(c)
    }

    @Test fun whoAnswersKeepsTheModel() {
        val idle = { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle() }
        LocalModel.delete(c); LocalModel.mode = LocalModel.OFFLINE
        CloudApi.setUrl(c, "")
        assertEquals(null, LocalLlm.source(c)); assertEquals(null, LocalLlm.provider(c))
        LocalModel.file(c).apply { parentFile!!.mkdirs(); writeText("model") }
        assertEquals(LocalModel.ALWAYS, LocalLlm.source(c)); assertFalse(LocalLlm.provider(c)!!.leavesPhone)
        val a = org.robolectric.Robolectric.buildActivity(org.airanis.core.ui.SettingsActivity::class.java).setup().get()
        val W = org.airanis.core.ui.WhoAnswers; val phone = org.airanis.core.ui.WhoAnswers.Source.PHONE; val api = org.airanis.core.ui.WhoAnswers.Source.API
        val server = org.airanis.core.ui.WhoAnswers.Source.SERVER
        assertFalse("no API yet", W.use(a, api)); assertFalse(W.use(a, server)); assertEquals(phone, W.current(a))
        CloudApi.setUrl(c, "https://api.example.org/v1")
        assertTrue(W.use(a, api)); W.setFallback(false); assertEquals(api, W.current(a)); assertTrue(LocalLlm.provider(c)!!.leavesPhone)
        assertTrue(W.use(a, phone)); assertEquals(phone, W.current(a)); assertFalse(LocalLlm.provider(c)!!.leavesPhone); assertTrue(CloudApi.ready(c))
        assertTrue(W.use(a, api)); assertTrue(W.fallback(a)); assertEquals(org.airanis.core.Net.online(c), LocalLlm.provider(c)!!.leavesPhone)
        // With a server.
        Airanis.reconfigure(Airanis.config.copy(gatewayUrl = "https://home.example.org", local = false))
        try {
            CloudApi.setEnabled(c, false); assertEquals(server, W.current(a)); assertFalse(LocalModel.answersHere(c) && org.airanis.core.Net.online(c))
            assertTrue(W.use(a, phone)); assertTrue(LocalModel.answersHere(c)); assertEquals(phone, W.current(a))
            assertTrue(W.use(a, server)); assertEquals(server, W.current(a)); assertTrue(W.fallback(a))
        } finally { Airanis.reconfigure(Airanis.config.copy(gatewayUrl = "", local = true)); CloudApi.setEnabled(c, true) }
        idle()
        assertEquals("model", LocalModel.file(c).readText())
        LocalModel.delete(c); assertTrue(LocalLlm.provider(c)!!.leavesPhone)
        CloudApi.setUrl(c, ""); CloudApi.setEnabled(c, false)
    }

    @Test fun severalModels() {
        LocalModel.models(c).forEach { LocalModel.delete(c, it) }
        assertFalse(LocalModel.ready(c))
        fun import(name: String, text: String) { val f = File(c.cacheDir, name).apply { writeText(text) }; LocalModel.importFrom(c, android.net.Uri.fromFile(f)) {} }
        // The one of the former version keeps its name, and answers.
        File(LocalModel.file(c).parentFile!!, "phone-llm.task").writeText("old")
        assertEquals("old", LocalModel.file(c).readText())
        import("a.task", "first"); import("b.task", "second")
        assertEquals(3, LocalModel.models(c).size)
        assertEquals("the last one put in", "second", LocalModel.file(c).readText())
        LocalModel.choose(c, LocalModel.models(c).first { it.readText() == "old" })
        val a = org.robolectric.Robolectric.buildActivity(org.airanis.core.ui.SettingsActivity::class.java,
            android.content.Intent().putExtra(org.airanis.core.ui.SettingsActivity.EXTRA_TAB, "model")).setup().get()
        val first = LocalModel.models(c).first { it.readText() == "first" }
        a.window.decorView.findViewWithTag<android.view.View>("model_${first.name}").performClick()
        assertEquals(first, LocalModel.file(c)); assertEquals(3, LocalModel.models(c).size)
        LocalModel.cancel(c); assertEquals("cancelling a download deletes no model", 3, LocalModel.models(c).size)
        LocalModel.delete(c, first)
        assertEquals(2, LocalModel.models(c).size); assertTrue(LocalModel.ready(c))
        LocalModel.models(c).forEach { LocalModel.delete(c, it) }
    }

    @Test fun modelFormats() {
        fun model(meta: String) = File(c.cacheDir, "m.task").apply { ZipOutputStream(outputStream()).use { z -> z.putNextEntry(ZipEntry("METADATA")); z.write(meta.toByteArray()); z.closeEntry() } }
        assertEquals(LocalModel.Format.CHATML, LocalModel.formatOf(model("*\n<|im_end|>v<|im_start|>system")))
        assertEquals(LocalModel.Format.PHI, LocalModel.formatOf(model("<|end|><|user|><|assistant|>")))
        assertEquals(LocalModel.Format.GEMMA, LocalModel.formatOf(model("<start_of_turn>user")))
        assertEquals(LocalModel.Format.GEMMA, LocalModel.formatOf(File(c.cacheDir, "none")))
        val talk = listOf(Message("user", "Hi"), Message("assistant", "Hello"), Message("user", "Bye"))
        assertEquals("<|im_start|>system\nRULES<|im_end|>\n<|im_start|>user\nHi<|im_end|>\n<|im_start|>assistant\nHello<|im_end|>\n<|im_start|>user\nBye<|im_end|>\n<|im_start|>assistant\n",
            LocalModel.prompt("RULES", talk, LocalModel.Format.CHATML))
        assertEquals("<|system|>RULES<|end|><|user|>Hi<|end|><|assistant|>Hello<|end|><|user|>Bye<|end|><|assistant|>", LocalModel.prompt("RULES", talk, LocalModel.Format.PHI))
        // Twelve gigabytes: the small one is advised, the big one comes with a warning.
        val am = org.robolectric.Shadows.shadowOf(c.getSystemService(android.app.ActivityManager::class.java))
        for ((gb, best) in mapOf(4 to null, 8 to "Qwen 2.5 1.5B", 12 to "Qwen 2.5 1.5B", 16 to "Phi-4 mini 3.8B")) {
            am.setMemoryInfo(android.app.ActivityManager.MemoryInfo().apply { totalMem = (gb * 0.95 * 1073741824).toLong() })
            assertEquals(best, LocalModel.best(c)?.label)
        }
        assertTrue(LocalModel.CHOICES.all { it.url.startsWith("https://") && it.sha256.length == 64 && it.licence.isNotBlank() })
    }
}
