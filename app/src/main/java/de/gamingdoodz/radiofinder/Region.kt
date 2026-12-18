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

    fun load(c: Context) { current = Settings.region(c) }

    /** Land für "bekannte Lieder": DE bei Deutsch-Einstellung, sonst Land des Handys (Sprache/Region, kein Standort). */
    fun country(): String = when (current) {
        "dach", "dach_en" -> "DE"
        else -> java.util.Locale.getDefault().country.uppercase().let { if (it.length == 2) it else "DE" }
    }

    /** Heimat-Länder des Nutzers: in DE/AT/CH die DACH-Länder, sonst das eigene Land (aus Einstellung/Handy-Region, kein Standort). */
    fun home(): Set<String> = country().let { if (it in dach) setOf("DE", "AT", "CH", "LI") else setOf(it) }

    fun label(c: Context) = when (Settings.region(c)) { "dach" -> "DE, AT, CH"; "eu" -> "Europa"; "dach_en" -> "DE, AT, CH + Englisch"; "all" -> "Weltweit"; else -> "DE, AT, CH" }

    /** cc = Länderkürzel vom Server; null = unbekannt (alter Server), dann erlauben. */
    fun allows(cc: String?): Boolean {
        if (cc == null) return true
        val c = cc.uppercase()
        return when (current) {
            "dach" -> c in dach
            "eu" -> c in europe
            "all" -> true
            else -> c in dach || c in english
        }
    }
}
