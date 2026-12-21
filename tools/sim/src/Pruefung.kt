package de.gamingdoodz.radiofinder

/**
 * Kurzprüfung der Fälle vom 21.12. mit echten Daten (MODE=pruefung): kein Mix-Lauf, nur wenige Abfragen.
 * 1) Weihnachts-Mix: gibt es im echten Stand genug Weihnachtslieder, auch wenn 7 Sender gesperrt sind?
 * 2) Live-Karten: wie oft ist ein Lied schon vorbei, wenn man es nach ~25 s antippt (alte Grenze 60 s Rest gegen neue 90 s)?
 */
fun pruefung() {
    say("# Hitradar – Prüfung der Fälle vom 21.12. (${java.time.LocalDateTime.now()})")
    val first = sync()
    if (live.isEmpty() || first.text == null) { say("Server nicht erreichbar – Abbruch"); save(); return }
    val offset = System.currentTimeMillis() - serverT
    say("- ${live.size} Sender mit Titel, Uhr-Abweichung ${offset / 1000} s")
    val now0 = System.currentTimeMillis() - offset

    // ---- 1) Weihnachts-Mix ----
    val brandSet = HashSet<String>().also { b -> live.values.forEach { MixLogic.stationBrands(it.name).forEach { x -> b.add(x) } } }
    val xmas = live.entries.filter { (_, l) -> MixLogic.isMusicTitle(l.title) && (l.title.contains(" - ") || l.title.contains(" – ")) && MixLogic.isXmasSong(l.title) &&
        !MixLogic.isProgramTitle(l.title, brandSet) }
    fun age(l: Live, now: Long) = now - l.since
    // streng: Anfang bekannt, nicht fast vorbei (wie ranked); Notstufe: auch unbekannter Anfang, bis 3 Min. Sichtzeit
    val strict = xmas.filter { (_, l) -> l.exact && !MixLogic.almostOver(age(l, now0), 0L, if (l.acc >= 0) l.acc * 1000L else 10_000L) }.map { it.key }
    val relaxedOnly = xmas.filter { (_, l) -> !l.exact && now0 - l.seen < 180_000L }.map { it.key }
    say()
    say("## 1) Weihnachtslieder, die gerade laufen")
    say("- insgesamt ${xmas.size} Sender mit Weihnachtslied, davon streng nutzbar (Anfang bekannt, nicht fast vorbei): ${strict.size}, nur in der Notstufe (Anfang unbekannt): ${relaxedOnly.size}")
    val rnd = java.util.Random(7); var okStrict = 0; var okRelaxed = 0; val trials = 200
    repeat(trials) {
        val banned = live.keys.shuffled(rnd).take(7).toSet()
        if (strict.any { it !in banned }) okStrict++
        if ((strict + relaxedOnly).any { it !in banned }) okRelaxed++
    }
    say("- 200 Zufallsfälle mit 7 gesperrten Sendern: streng findet ein Lied in $okStrict, mit Notstufe in $okRelaxed")
    xmas.take(12).forEach { (_, l) -> say("  - ${l.name}: ${l.title} (${if (l.exact) "Anfang bekannt, seit ${age(l, now0) / 1000} s" else "Anfang unbekannt"})") }

    // ---- 2) Live-Karten gegen den echten Datenstrom ----
    say()
    say("## 2) Live-Karte antippen: ist das Lied dann schon vorbei? (echter Titelwechsel im Datenstrom)")
    val cand = live.entries.filter { (_, l) -> MixLogic.isMusicTitle(l.title) && l.exact && l.url.startsWith("http") && !l.url.contains(".m3u8") }
        .distinctBy { MixLogic.stationBaseName(it.value.name) }.shuffled(java.util.Random(3)).take(60)
    cand.forEach { (id, l) -> Messen.namen[id] = l.name }
    Messen.start(cand.map { it.key to it.value.url })
    Thread.sleep(90_000)
    val dur = 210_000L   // angenommene Radio-Liedlänge (Katalog ist hier nicht verfügbar)
    var oldShown = 0; var oldBad = 0; var newShown = 0; var newBad = 0
    for (round in 1..4) {
        sync()
        val t0 = System.currentTimeMillis(); val n0 = t0 - offset
        val shown = live.entries.filter { (id, l) -> cand.any { it.key == id } && l.exact && MixLogic.isMusicTitle(l.title) }
        val snapshot = shown.map { (id, l) -> Triple(id, MixLogic.normalize(l.title), age(l, n0)) }
        Thread.sleep(25_000)   // Zeit bis zum Antippen und Verbinden
        for ((id, norm, a) in snapshot) {
            val left = dur - a
            if (left < 0) continue
            val changed = Messen.wechsel[id]?.any { w -> w.at in (t0 - 60_000L)..System.currentTimeMillis() && !MixLogic.sameSong(MixLogic.normalize(w.title), norm) } == true
            if (left >= 60_000L) { oldShown++; if (changed) oldBad++ }
            if (left >= 90_000L) { newShown++; if (changed) newBad++ }
        }
        if (round < 4) Thread.sleep(95_000)
    }
    Messen.stop = true
    say("- Alte Grenze (mind. 60 s Rest): $oldShown Karten, davon beim Antippen schon vorbei: $oldBad (${if (oldShown > 0) oldBad * 100 / oldShown else 0} %)")
    say("- Neue Grenze (mind. 90 s Rest): $newShown Karten, davon schon vorbei: $newBad (${if (newShown > 0) newBad * 100 / newShown else 0} %)")
    say("- Mitgehört: ${Messen.wechsel.size} Sender (Liedlänge 210 s angenommen, Antippen nach 25 s)")
    save()
}
