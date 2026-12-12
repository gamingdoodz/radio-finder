package de.gamingdoodz.radiofinder

import android.content.Context

/** Daumen hoch: Lieder, die dir gefallen (nur auf dem Handy gespeichert). "Mein Mix" nimmt sie bevorzugt und mehr von diesen Künstlern. */
object Likes {
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("likes", Context.MODE_PRIVATE)

    /** Gemerkte Lieder (Titel "Künstler - Lied"), neueste zuletzt. */
    fun all(c: Context): List<String> = prefs(c).getString("list", "").orEmpty().split('\n').filter { it.isNotBlank() }

    fun isLiked(c: Context, title: String) = all(c).any { MixLogic.songKey(it) == MixLogic.songKey(title) }

    /** Ein Tipp: merken, noch ein Tipp: wieder entfernen. Gibt zurück, ob das Lied jetzt gemerkt ist. Ein Daumen runter wird dabei aufgehoben. */
    fun toggle(c: Context, title: String): Boolean {
        val t = title.replace('\n', ' ').trim()
        if (t.isBlank()) return false
        val key = MixLogic.songKey(t)
        val rest = all(c).filter { MixLogic.songKey(it) != key }
        val now = rest.size == all(c).size
        val list = if (now) (rest + t).takeLast(200) else rest
        prefs(c).edit().putString("list", list.joinToString("\n")).apply()
        if (now) Dislikes.remove(c, t)
        return now
    }

    fun clear(c: Context) = prefs(c).edit().clear().apply()
}
