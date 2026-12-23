package de.gamingdoodz.radiofinder

import android.content.Context

/** Sender nur aus bestimmten Ländern (z. B. keine spanische Werbung). */
object Region {
    private val dach = setOf("DE", "AT", "CH", "LI", "LU")
    private val english = setOf("GB", "US", "IE", "CA", "AU", "NZ")
    private val europe = dach + setOf("GB", "IE", "NL", "BE", "FR", "IT", "ES", "PT", "DK", "SE", "NO", "FI", "PL", "CZ",
        "SK", "HU", "SI", "HR", "RO", "BG", "GR", "EE", "LV", "LT", "IS", "MT", "CY", "RS", "BA", "ME", "MK", "AL")

    val options = listOf(
        "dach" to ("Deutschland, Österreich, Schweiz" to "Nur deutschsprachige Sender (Standard)"),
        "dach_en" to ("Deutschsprachig + Englisch" to "Dazu Sender aus UK, USA, Irland, Kanada, Australien"),
        "eu" to ("Europa" to "Alle europäischen Sender"),
        "all" to ("Weltweit" to "Alle ~50.000 Sender"),
    )

    @Volatile private var current = "dach"
    fun regionKey() = current

    /** Vom Nutzer gewähltes Heimatland ("" = automatisch). */
    @Volatile private var homePref = emptyList<String>()
    val countries = listOf("DE" to "Deutschland", "AT" to "Österreich", "CH" to "Schweiz", "US" to "USA", "GB" to "Großbritannien",
        "IE" to "Irland", "CA" to "Kanada", "AU" to "Australien", "FR" to "Frankreich", "IT" to "Italien", "ES" to "Spanien",
        "NL" to "Niederlande", "PL" to "Polen", "TR" to "Türkei", "BR" to "Brasilien")

    fun load(c: Context) { current = Settings.region(c); homePref = Settings.homeCountries(c) }
    fun homeLabel() = if (homePref.isEmpty()) "Automatisch" else homePref.joinToString(", ") { k -> countries.firstOrNull { it.first == k }?.second ?: k }

    /** Länder mit gleicher Sprache wie die Heimat plus Englisch: nach der Heimat, vor dem Rest. */
    fun related(): Set<String> = (if (home().any { it in dach }) dach else emptySet()) + english

    /** Land für "bekannte Lieder": DE bei Deutsch-Einstellung, sonst Land des Handys (Sprache/Region, kein Standort). */
    fun country(): String = if (homePref.isNotEmpty()) homePref.first() else when (current) {
        "dach", "dach_en" -> "DE"
        else -> java.util.Locale.getDefault().country.uppercase().let { if (it.length == 2) it else "DE" }
    }

    /** Heimat-Länder des Nutzers: in DE/AT/CH die DACH-Länder, sonst das eigene Land (aus Einstellung/Handy-Region, kein Standort). */
    fun home(): Set<String> = if (homePref.isNotEmpty()) homePref.toSet() else country().let { if (it in dach) setOf("DE", "AT", "CH", "LI") else setOf(it) }

    fun label(c: Context) = when (Settings.region(c)) { "dach" -> "DE, AT, CH"; "eu" -> "Europa"; "dach_en" -> "DE, AT, CH + Englisch"; "all" -> "Weltweit"; else -> "DE, AT, CH" }

    /** cc = Länderkürzel vom Server; null = unbekannt (alter Server), dann erlauben. */
    fun allows(cc: String?): Boolean {
        if (cc == null) return true
        val c = cc.uppercase()
        if (homePref.isNotEmpty() && c in home()) return true
        return when (current) {
            "dach" -> c in dach
            "eu" -> c in europe
            "all" -> true
            else -> c in dach || c in english
        }
    }
}
