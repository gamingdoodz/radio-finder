package de.gamingdoodz.radiofinder

/** Texte für „Hitradar offen erklärt“ (Mehr → Info). Nur Dinge, die die App wirklich tut. */
object Erklaerung {
    class Karte(val icon: Int, val titel: String, val kurz: String, val punkte: List<String>)

    val karten = listOf(
        Karte(R.drawable.ic_radar, "Was ist Hitradar?", "Kostenlos, ohne Werbung, ohne Konto", listOf(
            "Hitradar zeigt, welches Lied gerade auf welchem Radiosender läuft („● LIVE“).",
            "Du kannst Radio, freie Musik, Hörspiele, Podcasts und Hörbücher hören.",
            "Kostenlos, ohne Werbung, ohne Konto, ohne Anmeldung.",
            "Eine private Hobby-App von einem Einzelentwickler („gamingdoodz“).",
        )),
        Karte(R.drawable.ic_radio, "Woher kommt die Musik?", "Direkt vom Sender, nie über uns", listOf(
            "Radio: Dein Handy verbindet sich direkt mit dem Sender, wie bei jedem Internetradio.",
            "Unser Server spielt keine Musik ab, leitet nichts durch und speichert nichts davon.",
            "Der Server kennt nur Fakten: welcher Titel gerade wo läuft, aus den öffentlichen Titelangaben der Sender.",
            "Nichts wird aufgenommen, geschnitten oder zusammengesetzt. Der Hit-Mix schaltet nur zwischen Live-Sendern um, wie Zappen.",
            "Freie Musik nur über offizielle Schnittstellen und freie Lizenzen: Jamendo, Audius und „Hitradar Originals“ (selbst erzeugte Lieder, als KI-erzeugt gekennzeichnet). Künstler und Link werden angezeigt.",
            "Deezer liefert nur Cover und 30-Sekunden-Vorschauen.",
            "Es gibt keine Liedtexte in der App.",
        )),
        Karte(R.drawable.ic_bolt, "Der Hit-Mix", "Wie er Lieder und Sender wählt", listOf(
            "Du tippst ein Lied oder einen Mix an. Hitradar sucht Sender, auf denen gerade ein passendes Lied anfängt.",
            "Ein laufendes Lied wird nicht mitten in der Musik abgeschnitten. Gewechselt wird bei Pause, Ansage oder Werbung.",
            "„Weiter“ springt zum nächsten passenden Lied, „Zurück“ zum vorigen.",
            "Wählst du bewusst einen Sender, bleibt er dein Sender. Nur Mixe und angetippte Lieder wechseln selbst.",
            "Eigene Regeln findest du unter Mehr → Mix-Regeln (Sprache, Werbung, Sperrdauer, jeweils auch „Automatisch“).",
        )),
        Karte(R.drawable.ic_eq, "Erkennung von Werbung und Sprache", "Passiert nur auf deinem Handy", listOf(
            "Ein kleines Erkennungsmodell (YAMNet, freie Lizenz) hört in den laufenden Ton: Musik, Gesang oder Sprache?",
            "Das passiert nur im Speicher deines Handys. Kein Ton wird gespeichert oder verschickt.",
            "Dazu kommen der Liedtitel des Senders, die Liedlänge und gelernte Werbezeiten je Sender.",
            "Ehrlich: Das ist eine Schätzung. Manchmal irrt sie sich, zum Beispiel bei Gesang in Werbespots.",
        )),
        Karte(R.drawable.ic_stop, "Werbung stumm und Vorhören", "Nichts wird entfernt oder umgangen", listOf(
            "„Stumm“ heißt nur: leiser gestellt. Nichts wird herausgeschnitten, das Programm des Senders läuft unverändert weiter.",
            "Werbung, die der Sender vor dem Stream spielt (Pre-Roll), wird nicht umgangen.",
            "Vorhören: Kurz vor Liedende hört die App stumm in einen anderen Sender, damit der Wechsel ohne Pause klappt. Nichts wird gespeichert.",
            "Das kostet etwas Daten, im WLAN öfter, mobil seltener. In Android Auto ist Vorhören aus.",
            "Der Sender sieht dabei, wie immer beim Hören, deine IP-Adresse.",
        )),
        Karte(R.drawable.ic_cast, "Android Auto, Alexa, Casten", "Immer direkt vom Sender", listOf(
            "Android Auto: Ordner für Musik, Hörwelt, Bibliothek und Verkehr. Das Display zeigt, was die App gerade tut (Suche, Werbung, Stumm).",
            "Verkehr: nur auf Tipp. Die App holt öffentliche Autobahn-Meldungen der Autobahn GmbH und liest sie vor. Dein Standort bleibt auf dem Handy.",
            "Alexa: Amazon verarbeitet deine Sprache. Unser Server bekommt nur die erkannte Anfrage und antwortet mit der Sender-Adresse. Die Musik kommt direkt vom Sender.",
            "Casten: Das Cast-Gerät bekommt die Sender-Adresse und verbindet sich selbst. Nur Sender mit https, nichts läuft über unseren Server.",
        )),
        Karte(R.drawable.ic_share, "Was wird gesendet?", "Immer anonym, ohne Konto", listOf(
            "Keine Kennung, kein Konto, kein Gerätebezug. Auf unserem Server werden keine IP-Adressen gespeichert.",
            "Suchbegriff und Land/Region gehen an unseren Server, damit die Antwort schnell kommt.",
            "„Wünsch dir was“: Der Wunschtext geht zum Auswählen der Musikrichtung an unseren Server und wird nicht dauerhaft gespeichert.",
            "„Anonym beitragen“ (abschaltbar unter Mehr): gehörte oder gemerkte Titel und Mix-Arten. Der Server zählt nur Summen pro Tag und löscht sie nach 7 Tagen.",
            "Hörer-Meldungen: Sender-ID, Liedtitel und Zeitpunkt, wenn dein Handy einen Liedstart oder lange Sprache/Werbung hört. So wird die Laufleiste für alle genauer.",
            "Werbedauer je Sender: nur Sender-ID und Sekunden.",
            "Unser Server steht in Frankfurt und läuft nur für Hitradar.",
        )),
        Karte(R.drawable.ic_mic, "Was du selbst auslöst", "Nur auf deinen Tipp", listOf(
            "Diagnose senden (Mehr → Hilfe): nur wenn du tippst. Der Text enthält Sender, Titel, Gründe für Wechsel und Zahlen. Er wird nach 14 Tagen gelöscht, auf dem Handy gleich nach dem Senden.",
            "Versteckter Testmodus (7× auf die Version tippen): nur wenn du ihn startest. Zufallscode, 3 Tage. Der Server hört dabei den getesteten Sender mit und speichert nur Zahlen, keine Audiodaten.",
            "Standort (freiwillig, grob): nur für Verkehr. Bleibt auf dem Handy und geht nie an unseren Server.",
        )),
        Karte(R.drawable.ic_library, "Was nur auf dem Handy bleibt", "App löschen = alles weg", listOf(
            "Favoriten, Verlauf, Playlists, Likes, Einstellungen und Wecker.",
            "Die Erkennung von Sprache und Werbung.",
            "Welche Musik-Apps installiert sind (nur um passende Knöpfe zu zeigen).",
        )),
        Karte(R.drawable.ic_search, "Wer sieht trotzdem etwas?", "Wie bei jeder Webseite: die IP-Adresse", listOf(
            "Radiosender, Deezer, Jamendo, Audius, Internet Archive/LibriVox, Apple Podcasts und die Autobahn GmbH sehen beim Abruf deine IP-Adresse.",
            "GitHub liest die Notbremse (eine Datei, mit der der Entwickler die App im Notfall drosseln kann).",
            "Google Play: Update-Hinweise.",
            "Alexa: Amazon, wenn du den Skill nutzt.",
            "Für deren Datenverarbeitung gelten die Erklärungen dieser Anbieter.",
        )),
        Karte(R.drawable.ic_book, "Was wir nicht versprechen", "Ehrlich bleiben", listOf(
            "Hitradar ist sorgfältig gebaut, aber keine Rechtsberatung und keine Rechtsgarantie.",
            "Sender, Lieder und Logos gehören ihren Eigentümern. Meldet sich ein Rechteinhaber oder Sender, wird der Eintrag entfernt: hitradar.app@gmail.com",
            "Erkennung und Anzeige können Fehler machen.",
            "Genaueres steht in der Datenschutzerklärung und im Impressum (Knöpfe unten).",
        )),
    )
}
