package org.airanis.core

import android.content.Context

/** The chat settings, remembered between conversations (temporary is per conversation). */
data class ChatOptions(
    val model: String = "",            // empty: the harness's default model
    val think: Boolean = false,        // deep thinking (slower, more careful answers)
    val memory: Boolean = true,        // read and feed the user's memory
    val tools: Set<String> = emptySet(),
    val temporary: Boolean = false,
    val style: String = "",            // "" balanced (the model's default), "precise" or "creative"
    val instructions: String = "",     // personal instructions, sent with every conversation
    val memoryMode: String = "",       // "explicit": memory only when asked (a mini-app's chat, never saved here)
    val routing: Boolean = true,       // false: the tools given and no others (a mini-app's chat with "only"; never saved here)
    val live: String = "",             // the pictures of the last message are what the camera or the screen shows (Live; never saved here)
) {
    fun temperature(): Double? = when (style) { "precise" -> 0.2; "creative" -> 1.0; else -> null }

    companion object {
        private fun prefs(c: Context) = c.getSharedPreferences("airanis_chat", Context.MODE_PRIVATE)

        fun load(c: Context): ChatOptions = prefs(c).let {
            ChatOptions(it.getString("model", "").orEmpty(), it.getBoolean("think", false), it.getBoolean("memory", true),
                it.getStringSet("tools", emptySet()).orEmpty().toSet(), style = it.getString("style", "").orEmpty(),
                instructions = it.getString("instructions", "").orEmpty())
        }

        fun save(c: Context, o: ChatOptions) = prefs(c).edit().putString("model", o.model).putBoolean("think", o.think)
            .putBoolean("memory", o.memory).putStringSet("tools", o.tools).putString("style", o.style)
            .putString("instructions", o.instructions).apply()

        /** How many recent conversations the drawer shows before "See all" (0: all of them). */
        fun recentCount(c: Context): Int = prefs(c).getInt("recent_count", 5)
        fun setRecentCount(c: Context, n: Int) = prefs(c).edit().putInt("recent_count", n).apply()
        val RECENT_CHOICES = listOf(3, 5, 10, 20, 50, 0)

        /** Mini-apps the person chose to hide from the grid (Settings › Mini-apps). */
        fun hiddenMiniApps(c: Context): Set<String> = prefs(c).getStringSet("hidden_mini_apps", emptySet()).orEmpty().toSet()
        fun setMiniAppHidden(c: Context, id: String, hidden: Boolean) {
            val now = hiddenMiniApps(c).let { if (hidden) it + id else it - id }
            prefs(c).edit().putStringSet("hidden_mini_apps", now).apply()
        }
    }
}
