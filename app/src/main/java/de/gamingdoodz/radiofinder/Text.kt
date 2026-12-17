// Hitradar
package de.gamingdoodz.radiofinder

/** Liedtitel aus dem Radio säubern (z. B. "Don&#8217;t" -> "Don’t"). */
object Text {
    private val entity = Regex("&(#\\d+|#x[0-9a-fA-F]+|amp|quot|apos|lt|gt|nbsp);")

    /** Zierzeichen vorn (Schraegstrich, senkrechter Strich ...) weg, z. B. "/ Sia - Snowman". */
    private fun lead(t: String) = t.trimStart('/', '\\', '|', '>', '~', ' ', '\u00a0')

    fun clean(raw: String): String = lead(cleanRaw(raw))

    /** Manche Sender schicken Metadaten als Schlüssel="Wert": Künstler - text="Titel" song_spot="M" MediaBaseId=... */
    private val kv = Regex("^(.*?)\\s*-\\s*text=\"([^\"]*)\"")
    private val kvOnly = Regex("^text=\"([^\"]*)\"")

    private fun cleanRaw(raw0: String): String {
        val raw = kv.find(raw0.trim())?.let { m -> m.groupValues[1].trim().let { a -> if (a.isEmpty()) m.groupValues[2] else a + " - " + m.groupValues[2] } }
            ?: kvOnly.find(raw0.trim())?.groupValues?.get(1) ?: raw0
        // "Eminem_Lose_Yourself" -> "Eminem Lose Yourself"
        val s = if (raw.contains('_')) raw.replace(Regex("_+"), " ").replace(Regex("\\s+"), " ") else raw
        if (!s.contains('&')) return s.trim()
        return entity.replace(s) { m ->
            val e = m.groupValues[1]
            when {
                e.startsWith("#x") -> e.drop(2).toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: m.value
                e.startsWith("#") -> e.drop(1).toIntOrNull()?.let { String(Character.toChars(it)) } ?: m.value
                e == "amp" -> "&"; e == "quot" -> "\""; e == "apos" -> "'"
                e == "lt" -> "<"; e == "gt" -> ">"; else -> " "
            }
        }.trim()
    }
}
