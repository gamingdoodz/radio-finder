package de.gamingdoodz.radiofinder

// Platzhalter, damit MixLogic.kt (aus der App kopiert) ohne Android übersetzt.
object SoundSense { enum class State { MUSIC, TALK, UNKNOWN } }
object Scanner {
    fun normalize(s: String): String = MixLogic.normalize(s)
    fun words(query: String): List<String> = normalize(query).split(" ").filter { it.isNotBlank() }
}
