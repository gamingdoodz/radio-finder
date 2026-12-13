# Hitradar – Projektwissen

Stand: 26.11.2026. Diese Datei ist die gemeinsame Grundlage für alle Chats im Projekt „Hitradar“.
Wer etwas Wichtiges ändert, trägt es hier ein (Abschnitt „Verlauf“).

## So arbeitet das Projekt (ein Chat, mehrere Threads)

- Es gibt **einen** Chat. Er ist die Leitung und verteilt die Arbeit selbst auf parallele Threads (Unteragenten),
  je Thema einer: **Android Auto**, **Hit-Mix**, **App allgemein**, **Server**, **Play-Store/Build**.
- Jeder Thread arbeitet in einer eigenen Arbeitskopie (git worktree), bleibt bei seinem Thema und meldet der Leitung, was er geändert hat.
- Die Leitung führt die Änderungen zusammen (`git pull --rebase`, Konflikte selbst lösen), lässt einmal bauen,
  behebt Fehler, lädt bei Grün höchstens einmal am Tag hoch und berichtet Betreiber kurz.
- Selbstständig arbeiten: nicht nachfragen, wenn es eine vernünftige Lösung gibt; nur bei Kosten, Löschen von Daten oder echten Geschmacksfragen fragen.
- Repo holen: `add_repo` (owner gamingdoodz, repo radio-finder, access push), klonen, diese Datei lesen.
- Wichtiges unten unter „Verlauf“ eintragen und „Offen“ aktuell halten.

## Regeln (immer)

- **Rechtssicher (Betreiber, 27.11.):** Radio nur direkt vom Sender abspielen, nie speichern, zusammenschneiden oder über den Server weiterleiten. Musik auf Abruf nur mit freier Lizenz/offizieller API. Keine Liedtexte ohne Lizenz. Details: `docs/ARCHITEKTUR-CHECK.md` Abschnitt 11.

- Antworten auf Deutsch, kurz und knackig. Betreiber ist Elektriker, hat keinen PC, arbeitet nur mit dem Handy (Galaxy S25 Ultra).
- Commits immer als `user.name "gamingdoodz"`, `user.email "gamingdoodz@users.noreply.github.com"`. Keine Mitautor- oder Sitzungs-Zeilen in Commit-Texten (Workflow „Prüfregel Commit-Texte“ wird sonst rot).
- Nirgends erwähnen, womit die App gebaut wurde (nicht in App, Code oder Commit-Texten). Entwickler ist „gamingdoodz“.
- Alles muss kostenlos bleiben, keine laufenden Kosten, nichts, was automatisch bezahlt.
- Keine Geheimnisse ausgeben (Passwörter, Tokens, Schlüssel), auch nicht in Actions-Protokollen. Das Repo ist **öffentlich**.
- Pro Tag höchstens so oft in den Play-Test hochladen wie nötig (Google hat ein Tageslimit).

- **Sparsam (Betreiber, 3.12.):** Threads kurz halten, nur nötige Dateien lesen, kein großer Umbau ohne Grund, keine langen Berichte, günstigeres Modell reicht. Neue Threads: erst diese Datei lesen, Rest nur bei Bedarf.

## Repo und Bauen

- GitHub: `gamingdoodz/radio-finder` (öffentlich). Paket `de.gamingdoodz.hitradar`, Code-Namespace `de.gamingdoodz.radiofinder`.
- App-Code: `app/src/main/java/de/gamingdoodz/radiofinder/` (Kotlin, Media3).
- Workflow **„App bauen“** (`.github/workflows/build.yml`): baut bei jedem Push; lädt in den internen + geschlossenen Play-Test hoch
  bei `gh workflow run "App bauen" --ref main`, täglich morgens per Zeitplan oder mit `[play]` in der Commit-Nachricht.
  Versionsnummer = Lauf-Nummer (`1.0.<run_number>`).
- Kein Android-SDK in der Cloud-Umgebung: Kompilieren nur über den Workflow.

## Wichtige Dateien der App

- `config/servers.json` – Server-Adressen für die App (bei Umzug hier ändern).
- `PlaybackService.kt` – Hintergrund-Wiedergabe, Android Auto (Listen, Suche, Sprachbefehle), Casten, Schlaf-Timer, Wecker-Einblenden,
  Werbung stumm, Weiterspielen nach dem letzten Lied. Android Auto darf nie „Auswahl konnte nicht geladen werden“ zeigen:
  `onSetMediaItems`/`onAddMediaItems` nie leer, Fehler abfangen, notfalls ein Sender mit Musik.
  Einträge: `news:` (Nachrichten), `hitmix:` (Hit-Mix-Kacheln), `hitmix:pl:` / `hitmix:my:` (Playlists), `st:` Sender, `jm:`/`au:` freie Lieder,
  `pc:`/`ia:`/`lv:` Hörspiele/Hörbücher.
- `HitMix.kt` – Hit-Mix: springt zu Sendern, auf denen gerade ein passender Hit anfängt. Lied-Ende aus dem Stream-Titel,
  Sprungbremse (max. 3 automatische Sprünge/Minute, nicht in den ersten 20 s), Stopp bleibt Stopp (nie von selbst wieder anfangen),
  Playlists zuerst mit eigenen Liedern, dann Genre. Wiedergabeliste „Als Nächstes“. Auswahl auf `Dispatchers.Default`, Übernahme auf Main.
- `MainActivity.kt` – Oberfläche. Tipps vor der Player-Verbindung werden nachgeholt (`pendingAction`).
- `LiveIndex.kt`, `Radar.kt` – was gerade wo läuft (Abgleich mit dem Server, Zwischenspeicher im Hintergrund neu berechnet).
- `WatchService.kt` – Wächter für Wunschlieder (Vordergrund-Dienst dataSync, Android-15-Zeitlimit beachtet).
- `Alarm.kt` – Radio-Wecker.

## Server

- Oracle Cloud Always Free, Frankfurt, `130.61.78.232` (2 Kerne, ~12 GB RAM, Speicher knapp).
- `server/radar.py` als `radar.service` (Port 8081) hinter Caddy: `https://130-61-78-232.sslip.io:8080` und 443. Eigene KI: `llm.service` nur bei Bedarf (`llm-proxy.socket` auf 8090 startet sie, nach 30 min ohne Anfrage aus; `server/llm-dienst.sh`).
- Push auf `server/**` startet **„Server aktualisieren“**. Ändert sich `server/ops/run.sh`, wird es auf dem Server ausgeführt
  (Ausgabe: `gh run view <id> --log`). Die Ausgabe läuft durch `.github/scripts/redact.py`.
- **Prüfregel Geheimnisse** (`.github/scripts/check-secrets-rule.sh`, Workflow „Prüfregel Geheimnisse“): in Server-Skripten und Workflows verboten:
  `set -x`, `env`/`printenv`, `systemctl cat`, `.env` anzeigen, `docker inspect`, Secrets per `echo`.

## Server teilen mit Valdrakor (das Spiel entscheidet)

- Auf demselben Server läuft Betreibers Spiel **Valdrakor** (`/opt/valdrakor`, Docker, Port 8100). **Das Spiel entscheidet, wer wie viel Leistung bekommt.**
- Das Spiel drosselt Hitradar per systemd (`/etc/systemd/system/radar.service.d/60-sparsam.conf`: 20 % CPU, 6.000 Sender, 50 gleichzeitig)
  und per Lastwächter (`valdrakor-last`). Diese Dateien fasst Hitradar nie an.
- **Serverabsprache** (Vorgabe von Valdrakor, Details: `docs/SERVER-ABSPRACHE.md` im Valdrakor-Repo, umgesetzt in `radar.py`):
  - Vorrang: Spiel vor Broker vor Hitradar vor Neuem.
  - Stufe `budget.hitradar.level` (`frei` / `sparsam` / `pause`) aus `/api/last`; ohne Netz aus `/run/serverabsprache/lage.json`, gleiches Feld.
    Datei fehlt oder älter als 2 Minuten: wie `sparsam`. Nach 15 Minuten ohne Datei selbst messen: Last je Kern ab 1,5 oder freier Speicher
    unter 10 % = `pause`, ab 1,0 oder unter 20 % = `sparsam`, sonst `frei`.
  - `frei` = normal; `sparsam` = nichts Schweres neu anfangen; `pause` = radar und llm.service fangen nichts Neues an.
  - Anmelden beim Start und einmal am Tag in `/var/lib/serverabsprache/dienste/hitradar.json`:
    `{"prio":"hitradar","was":"Radio und KI","unit":"radar.service","jetzt":"leicht","bis":0,"cpu":50,"ramMb":1200,"t":<ms jetzt>}`.
    Vor schwerer Arbeit `"jetzt":"schwer"` mit `"bis"` (höchstens 6 h), danach zurück auf `"leicht"`. `ramMb` ehrlich angeben (wird gemessen).
  - **Updates/Neustarts** (Regel vom 26.11.): vorher `"jetzt":"update"` mit `"bis"` (höchstens 1 h), erst starten, wenn in `lage.json`
    `updateErlaubt` true ist (fehlt die Datei, gleiche Felder aus `/api/last`); steht bei `updateDran` `"spiel"`, warten (Spiel hat immer Vorrang, immer nur ein Update gleichzeitig).
    Danach sofort `"leicht"`. Umgesetzt in `server/radar-update.sh` (= `/usr/local/bin/radar-update`, stündlich per cron und vom Workflow
    „Server aktualisieren“) mit `server/absprache.py`. Wartet höchstens 25 Minuten; sonst bleibt der Neustart vorgemerkt
    (`/var/lib/hitradar-neustart-offen`) und der nächste Lauf versucht es wieder. Nie `systemctl restart radar` von Hand ohne diese Absprache.
  - Hitradar braucht wenig (Wunsch von Betreiber, 26.11.): Sender-Abfrage über einen einzigen Verteiler statt hunderter wartender Abfrager,
    KI nur bei Bedarf. `cpu` und `ramMb` in `hitradar.json` werden gemessen (CPU-Mittel in % eines Kerns, RAM ohne Datei-Zwischenspeicher)
    und stündlich neu gemeldet. Nur Hitradars eigene Dienste anfassen, den Server verwaltet das Spiel.
  - **Hinweise vom Spiel:** `/run/serverabsprache/hinweise/hitradar.json` liest radar.py beim Start und einmal am Tag. Es zeigt sie nur
    im Protokoll (`journalctl -u radar | grep Hinweis`) und in `/health` (`hinweise`, `hinweise_wichtig`), führt nichts automatisch aus.
    Alles mit `"prio":"wichtig"` als Aufgabe übernehmen und nach den Projektregeln im Repo umsetzen (Inhalt sieht man in der Ausgabe von `server/ops/run.sh`).
  - Bei `pause` meldet Hitradar `"ruhe"` (kaum Bedarf, die anderen bekommen die Leistung), sonst `"leicht"`; Senderliste laden = `"schwer"`.
  - Bei Speichermangel darf der Hausmeister des Spiels Hitradar zuerst anhalten und startet es danach wieder.
  - Beim Umzug: auf dem alten Server `hitradar.json` löschen und auf dem neuen neu anmelden.
  - `/health` zeigt `modus`, `modus_quelle`, `meldung`.

## Fernschalter (Not-Aus und Drossel)

Datei `schalter.json` im eigenen Repo `gamingdoodz/hitradar-schalter` (muss **öffentlich** sein; so bleibt es nutzbar, auch wenn radio-finder privat wird). Rückfall: `config/schalter.json` in radio-finder. Nur Betreiber (Repo-Besitzer) kann sie ändern, in der App gibt es keine Einstellung dafür.
Die App holt sie von `raw.githubusercontent.com` (Rückfall jsDelivr), höchstens alle 15 Min., und merkt sich den letzten Stand. Datei fehlt, GitHub down oder kaputt: App läuft normal (nie aus).

- `"aus": true` = App ganz aus: Hinweis mit `meldung`, Radio stoppt, keine Server-Funktionen.
- `"drossel": 1` = Server-Abfragen 3x seltener. `"drossel": 2` = Server-Funktionen aus, Radio läuft weiter.
- Wirkt nur in Versionen mit Fernschalter (ab dem Build nach 12.12.). Ältere Versionen ignorieren ihn.

**Am Handy umstellen (GitHub-App oder Browser):**
1. GitHub öffnen, einloggen, Repo `gamingdoodz/hitradar-schalter`.
2. Datei `schalter.json` öffnen.
3. Stift-Symbol (Bearbeiten) tippen.
4. `false` bei `aus` auf `true` ändern (oder `drossel` auf 1 oder 2). Meldungstext darf geändert werden.
5. „Commit changes“ tippen, bestätigen. Nach spätestens ca. 20 Minuten greift es bei allen.
6. Zurückstellen genauso (`aus` wieder `false`, `drossel` wieder `0`).
Immer nur diese drei Felder ändern und die Anführungszeichen/Kommas stehen lassen.

## Offen

- Android Auto, Hit-Mix, Playlists, Nachrichten im Auto testen (nur gebaut, nicht im Auto geprüft). Ebenso Klang (Equalizer) und Klang-Erkennung (YAMNet).
- Prüfen, ob Hitradar `budget.hitradar.level` richtig liest, sobald Valdrakor es liefert (`/health` → `modus_quelle`).
- Server wartet auf das nächste Valdrakor-Update: `lage.json` fehlt, `/api/last` hat noch kein `updateErlaubt` (Stand 27.11. 8 Uhr).
  radar läuft seit 27.11. 7:43 schon mit dem neuen Stand (vom Spiel neu gestartet; Verteiler, Shoutcast, rechtssicher, Hinweise),
  radar läuft als root und schreibt `hitradar.json` selbst. Noch offen bis zur Freigabe: KI nur bei Bedarf (`llm-dienst.sh`, macht `ops/run.sh`).
  Danach prüfen, ob `updateErlaubt`/`updateDran` so ankommen, wie `absprache.py` sie liest.
- KI („Wünsch dir was“) ist auf diesem Server sehr langsam: ~0,7 Token/s (2 Kerne, mit dem Spiel geteilt), Kaltstart 24 s, eine Antwort ~27 s.
  Die App bekommt nach höchstens 12 s die Stichwort-Antwort, die KI rechnet im Hintergrund fertig und merkt sich die Antwort (beim nächsten Mal sofort).
  Möglich: kleineres Modell (Qwen2.5 0.5B, ~3x schneller, etwas ungenauer); das alte Modell (1,1 GB) löschen nur nach Betreibers OK.
- Architektur-Check (`docs/ARCHITEKTUR-CHECK.md`, 27.11.): Vorschläge warten auf Betreibers Freigabe. 1, 2 (App-Seite), 8, 9 und Media3 1.8.0 erledigt; Equalizer („Klang“) erledigt; als Nächstes eigene Musik vom Handy. Rechtssicherheit: Abschnitt 11 (keine Liedtexte, kein Mitschnitt, kein Weiterleiten).
- Suche/Mix nach Richtung am Handy prüfen (z. B. „Rock“ eingeben, Rock-Mix 30 Min. laufen lassen), Wecker ohne Netz testen.
- Server: Liedanfang („exact“). Kernliste seit 27.11. 19:00 live, um 21:20 aber nur noch 1,6 Abfragen/s, kern 150, anfang_bekannt 69.
  Ursache: die Kernliste richtete sich nach den gemessenen Abfragen; die messen aber nur, was fällig war → Kernliste schrumpfte immer weiter.
  Behoben (b6c13c2 + Leistungs-Schätzung: nur bei Stau zählt die Messung, sonst langsam mehr zutrauen; `/health` → `leistung_s`).
  Wartet auf den nächsten Neustart durch das Spiel. Danach `/health` → `anfang_bekannt` (Ziel: mehrere Hundert), `kern`, `abfragen_s`.
- Noch keine 12 Tester für den geschlossenen Test. Ideen: `docs/TESTER.md` (Google-Gruppe als Testerliste, Link per WhatsApp, Tester-Tausch).
- Betreiber am Handy prüfen: Weihnachts-Mix, schaltet er noch mitten im Lied? Ideen für lokale Erkennung: `docs/LOKAL-ERKENNUNG.md` (nächster Schritt: Pausen-Erkennung über Lautstärke).

## Verlauf

- 12.12. (nachts 2): „Mehr“: Werbe-Schalter zu einem, Hilfe oben; •••-Menü „Sender „X“ merken“; Musik-Tab: „Zuletzt gesucht“ (8 Suchen, löschbar). Wächter (Wunschlied) geprüft: spielt nur von selbst, wenn schon Musik läuft UND „Wunschlied sofort spielen“ an ist (Standard aus); sonst nur Benachrichtigung „Jetzt hören“ (5 Min.). Suche gruppiert + Tippen-Suche gab es schon. Nicht kompiliert, nicht hochgeladen.
- 12.12. (nachts): Beschriftungen klarer: Start „Zuletzt gehört“ (statt zweimal „Weiterhören“), Kachel „Kinder-Musik“ (≠ Kinder-Modus), „App startet mit“, Player-Menü „Optionen“. Nur Texte, nicht hochgeladen. Offene Geschmacksfragen an Betreiber im Thread „App übersichtlicher machen“.
- 12.12. (abends): Daumen hoch (`Likes.kt`, •••-Menü → Mein Mix nimmt gemerkte Lieder + Künstler bevorzugt), 0,15 s Ausblenden beim Wechsel (HitMix.switchTo), mehr Werbe-/Ansage-Wörter. Gebaut + Tests grün, noch nicht hochgeladen (heute schon 3 Uploads). Vorladen (warmUp), Einblenden, Daumen runter und Widget mit Hit-Mix-Knopf gab es schon.
- 12.12.: Fernschalter eingebaut (`config/schalter.json`, `Schalter.kt`): Not-Aus und Drossel, fail-open, siehe Abschnitt oben. Kommt mit dem nächsten Build zu den Nutzern.
- 2.12.: Betreiber gab frei: 1.0.204 (alle Verbesserungen vom 2.12.) im internen + geschlossenen Test. Offen: Betreiber prüft am Handy/im Auto.
- 2.12.: Hit-Mix wählt keine Lieder mit wenig Rest mehr (Unsicherheit des Server-Anfangs wird abgezogen; Länge unbekannt: nach 2 statt 3,5 Min. tabu; unter 2,5 Min. Rest weit nach hinten). Liedwechsel zusätzlich am Pegel-Einbruch erkannt (`SoundSense.quietWithin`, `MixLogic.isGap`); auf passendem Sender (Genre/Thema/Favorit) bleibt der Mix bei nahtlos folgendem Lied dran (`stationFits`). Wiedergabeliste (Android Auto zeigte nur 1 Eintrag, weil nur frisch angefangene Hits rein durften): wird jetzt mit weiteren passenden Sendern auf 5 aufgefüllt. Die normale App hat keine eigene Wiedergabeliste (nur Benachrichtigung/Auto).
- 2.12.: Hit-Mix schneidet nicht mehr mitten ins nächste Lied: Lief nach dem errechneten Liedende (Länge/Server-Anfang ungenau, Sender ohne neuen Titel) hörbar weiter Musik, wurde nach 20 s bzw. 1 Min. trotzdem umgeschaltet. Jetzt wird nur bei Pause/Moderation/Werbung gewechselt (`musicGoesOn`, `SoundSense.mostlyMusic`). Vorschlag „Erkennung lokal auf dem Handy“: `docs/LOKAL-ERKENNUNG.md`.
- 24.11.: Android Auto abgesichert, Hit-Mix wartet richtig, Stopp bleibt Stopp (1.0.126).
- 24.11.: Weiterspielen nach dem letzten Lied, Tippen beim Start, Wächter, Wecker, Suche ohne Ruckeln (1.0.128).
- 26.11.: Server richtet sich nach Valdrakor, Senderzahl nach Vorgabe, Serverabsprache (budget.hitradar.level, Meldung in dienste/hitradar.json), Prüfregel Geheimnisse, Neuladen der Senderliste nicht mehr alle 30 Minuten.
- 26.11.: Builds geprüft, alle grün. Hochladen macht der tägliche Zeitplan (läuft bei GitHub meist erst abends), daher kein zusätzlicher Upload von Hand am selben Tag. Tester-Ideen in `docs/TESTER.md`.
- 26.11.: Android Auto: Zwischenspeicher (Suche, Einträge, Listen) mit Obergrenze, alte Suche wird abgebrochen, höchstens 40 Radiotreffer. Nachrichten fallen nie mehr auf den Hit-Mix zurück (sonst Deutschlandfunk live). Notfall-Sender fest eingebaut, damit Auto nie „Auswahl konnte nicht geladen werden“ zeigt (auch ohne Server und ohne Senderliste). Playlists/Hit-Mix mit Fehler: trotzdem Musik.
- 26.11.: App allgemein: Wächter startet nach Absturz/Neustart wieder (statt hängender Anzeige), kein Absturz beim Schließen mit offenem Fenster, alter Player nach onStop wird nicht mehr benutzt, Wecker wird nach App-Update und Zeit-/Zeitzonenwechsel neu geplant, LiveIndex wirft alte Einträge weg (Speicher).
- 26.11.: Hit-Mix: gestoppter oder ersetzter Mix schaltet nie mehr von selbst um (Zähler je Start/Stopp), kein doppelter Mix bei schnellem Doppeltippen, Sprungbremse zählt nur echte Sprünge, keine zwei Sprünge gleichzeitig, Playlist-Lieder nur einmal laden, Stopp während des Starts spielt nichts ab.
- 26.11.: Server-Updates nur nach Absprache: "update" melden, auf updateErlaubt warten (nicht bei updateDran "spiel"), danach "leicht"; bei pause "ruhe" (radar-update.sh, absprache.py, Workflow wartet mit). Server holt main per fetch + reset --hard (main kann neu geschrieben sein). SSH zum Server lief um 19 Uhr in Zeitüberschreitung.
- 26.11.: Android Auto: Hörspiel-Ordner bleiben auch nach einem Neustart der App gefüllt (Shows werden gespeichert).
- 26.11.: Prüfregel Commit-Texte: Pushes mit Mitautor- oder Sitzungs-Zeilen werden rot. Ein Commit nachträglich bereinigt (main neu geschrieben, Inhalt gleich): alle Arbeitskopien mit `git pull --rebase` holen.
- 26.11.: App sparsamer: Werbe-Prüfung (jede Sekunde) und Positions-Speichern laufen nur noch während der Wiedergabe bzw. in den ersten ~3 Minuten nach Senderwechsel; Widget nur bei echter Änderung neu zeichnen; Hit-Mix baut die Liste „Als Nächstes“ nicht mehr alle 20 s neu, wenn sie gleich bleibt (weniger Arbeit für Android Auto); Server-Abgleich übernimmt nur geänderte Sender komplett; Verbindungen zum Server bleiben offen (Keep-Alive, kein neuer Verbindungsaufbau je Abfrage, entlastet auch den Server).
- 26.11.: Hitradar sparsamer: ein Verteiler statt 250 Abfrager (kaum noch Leerlauf-CPU), KI startet nur bei Bedarf (spart ~1 GB RAM), ehrliche cpu/ramMb stündlich gemeldet.
- 26.11.: Anmeldung mit "unit":"radar.service"; Hinweise des Spiels (hinweise/hitradar.json) werden täglich gelesen und in /health gezeigt. Update-Freigabe auch aus /api/last, falls lage.json fehlt (nach Neustart des Servers fehlte sie). Kurze Aussetzer von /api/last lassen die Stufe nicht mehr hin und her springen.
- 27.11.: Architektur-Check: Bauweise passt (Kotlin/Media3 + ein sparsamer Server), Vorschläge in `docs/ARCHITEKTUR-CHECK.md`. „App bauen“ startet nicht mehr bei reinen Doku-Änderungen (`docs/`, `*.md`, `alexa/`). README aktualisiert.
- 27.11.: Server-Adressen aus `config/servers.json` (App liest täglich, eingebaute als Rückfall). Zwischenspeicher für seltene Server-Antworten auf dem Handy. Kein Signier-Schlüssel mehr im Repo, Release nur mit Upload-Secret.
- 27.11.: Server: Shoutcast-2-Statusseite (`/statistics?json=1`) vor dem Anzapfen des Streams (weniger Daten/CPU). Wird erst nach Neustart über radar-update.sh aktiv.
- 27.11.: Media3 1.8.0 (Bau grün).
- 27.11.: Rechtssicher: Server-Mix (/mix) und Weiterleitung (/relay) abgeschaltet, Alexa spielt Sender direkt (nur https), Casten nur https-Sender, Archiv nur CC/gemeinfrei (ohne Great 78), Lizenzliste ergänzt.
- 27.11.: radar-update erkennt, wenn radar schon anders neu gestartet wurde (kein unnötiger Neustart). Play-Upload vom 26.11. abends erfolgreich.
- 27.11.: Klang-Voreinstellungen (Equalizer des Handys, `Klang.kt`): Aus, Mehr Bass, Klare Stimmen, Auto, Mehr Höhen.
- 27.11.: Langsamer Hit-Mix: Server fragte ~10.000 Sender reihum ab (bei den Grenzen des Spiels nur ~5 Abfragen/s), jeder Sender kam nur alle ~30 Min. dran, kein Liedanfang war bekannt. Jetzt Kernliste: Musik-Sender (DE/AT/CH zuerst) alle ~80 s, der Rest selten, gleiche Last. /health zeigt kern, abfragen_s, anfang_bekannt. App: Hit-Mix lädt Lieder, Genre-Sender und Server-Stand gleichzeitig, Weihnachts-/Kinder-Mix spielt auch Lieder mit unbekanntem Anfang statt nichts, leere Genre-Senderlisten werden 30 Min. gemerkt.
- 27.11.: Klang-Erkennung YAMNet auf dem Handy (`SoundSense.kt`): Werbung am Senderanfang stumm, bei erkannter Musik sofort laut. Nur kurz nach dem Umschalten aktiv, abschaltbar. Am Gerät testen!
- 27.11.: Hit-Mix wie ein Musikplayer: Lieder mit weniger als 1,5 Min. Rest werden nicht angesteuert; bei sekundengenau bekanntem Liedanfang (Titelwechsel im Stream) wird 1 s vor Liedende umgeschaltet; Klang-Erkennung läuft im Hit-Mix immer mit, Sprache zwischen Liedern (Moderation, Jingle, Werbung) wird sofort stumm und nach 3 s weitergeschaltet (mitten im Lied nie, z. B. Rap); Wechsel wird leise eingeblendet (nicht beim Casten); Zurück-Taste (Auto, Benachrichtigung, Kopfhörer) springt zum vorherigen Sender, live mit dem Lied, das dort jetzt läuft; Sender mit Herz: Mix bleibt dort, solange Musik läuft (nicht bei Weihnachten/Kinder); aktuelle bekannte Lieder stärker bevorzugt, bei Ära-Mixen (80er, 90er, 2000er, Oldies, Klassiker-Playlists) nicht; Kinder-Mix mit viel mehr bekannten Kinderliedern (Deezer-Suchen, Erkennungsliste inkl. Volkslieder und Disney) und mehr Kindersendern (App und Server-Liste).
- 27.11.: Hit-Mix: kürzere Lücke beim Umschalten. Vorladen nur kurz vor dem geplanten Wechsel (nächster Sender wird ~8 s vorher gewählt, Verbindung mit höchstens 8 KB aufgebaut), Player startet nach 1 s Puffer statt 2,5 s und lädt höchstens 20 s vor (spart Daten beim Umschalten), Sender, die lange zum Starten brauchen, werden gemerkt und seltener gewählt. Echtes Vorpuffern mit zweitem Player bewusst nicht (doppelter Datenverbrauch, Session/Equalizer hängen am Player).
- 27.11.: Zeitplan-Lauf von „App bauen“ lädt nicht mehr hoch, wenn in den letzten 20 Stunden schon von Hand hochgeladen wurde (höchstens 1 Upload am Tag).
- 27.11.: Hit-Mix schaltet nicht mehr fälschlich um: Slogan/Sendername als Titel mitten im Lied wird ignoriert, solange die Klang-Erkennung Musik hört; anders geschriebener Titel (Radio Edit, feat.) gilt als dasselbe Lied; Liedende laut Länge und veralteter Server-Stand schalten nicht um, solange noch Musik läuft (höchstens 20 s bzw. 1 Min. länger).
- 27.11.: Qualitätsrunde Suche/Mix: Suche nach einer Richtung („Rock“, „Rockmusik“, „hard rock“, „80er Hits“) zeigt nur diese Richtung (Mix-Knopf oben, Top-Songs der Richtung, passende Sender, freie Musik per Tag); „Rock DJ“, „Kid Rock“, „Metallica“ bleiben Lied-/Künstlersuche. Gleiches in Android Auto (Suche und „Spiel Rockmusik“). Regeln in `MixLogic.kt`, Tests in `app/src/test` (laufen bei „App bauen“ vor dem Bauen).
- 27.11.: Hit-Mix spielt keine falsche Musik mehr: Genre-Mixe ohne deutsche Pop-Charts (vorher Pop im Rock-Mix), nie „irgendeine Musik“ bei festen Mixen (Genre, Künstler, Playlist), Sender werden nach Tags geprüft (Hit-Sender mit „pop, rock, hits“ zählt nicht als Rocksender), Lieblingssender halten nur offene Mixe fest, Ersatz ist ein Sender der Richtung statt irgendeines Senders. Kein Umschalten mehr, wenn der Sender seinen Namen als Künstler schickt („ROCK ANTENNE - Wir rocken Bayern“). Lieder werden über ganze Wörter erkannt („Up“ passt nicht mehr zu „Superstar“).
- 27.11.: Wecker: kommt nach 40 s kein Radio (kein Netz, Sender kaputt), klingelt der Weckton des Handys (höchstens 4 Min., aus beim Stoppen oder sobald Radio spielt).
- 27.11.: Server `/list?t=tag:…`: ganzes Wort im Tag, DACH zuerst, mit Tags in der Antwort (App sortiert selbst aus). Aktiv nach dem nächsten Neustart über radar-update.sh.
- 27.11.: Wie große Musik-Apps: Funkloch/Tunnel/Netzwechsel überspringt keine Lieder mehr, Radio und Lieder verbinden von selbst neu (wachsende Pause bis 20 s, sofort wenn Netz zurück, höchstens 20 Min.); Hit-Mix springt ohne Netz nicht von Sender zu Sender. Radio länger als 30 s pausiert: beim Weiterspielen wieder live (kein alter Puffer, Liedzeit passt). Nach Werbung/Ansage-Stummschaltung und Mix-Wechsel geht die Lautstärke zurück auf den Wecker-Pegel statt sofort auf voll.
- 27.11.: 1.0.169 (Stand wie 1.0.168) als zweiter Upload des Tages in den internen + geschlossenen Play-Test hochgeladen (Betreiber hat freigegeben).
- 27.11.: Liedzeit: ohne bekannten Liedanfang keine Zeit mehr (vorher „Läuft seit 0:05“ = seit Einschalten, sah aus wie Liedzeit). Zurück zu einem Sender stellt den gemerkten Liedanfang wieder her. „Wächter“ heißt in der App jetzt „Abspielen, sobald es läuft“ / „Wunschlied“, weniger Hinweistexte.
- 27.11.: Bedienung: Player aufgeräumt („Mehr davon“, Teilen, Daumen runter im •••-Menü), kurze Erklärung beim ersten Hit-Mix, Daumen runter für Lied oder Künstler (`Dislikes.kt`, nur auf dem Handy, im •••-Menü wieder erlaubbar), Startseite „Weiterhören: Hit-Mix …“ mit dem letzten Mix, Suchvorschläge für Musikrichtungen beim Tippen, Lieder mit unbekanntem Anfang, die schon länger laufen, gelten als fast vorbei, gleiche Lautstärke zwischen Sendern (Pegel je Sender per Klang-Erkennung gemessen und gemerkt, Ausgleich ±8 dB über den Normalisierer, Android 9+).
- 27.11.: Liedzeit: laut.fm-Sender liefern Anfang/Ende sekundengenau (`LautFm.kt`, Handy fragt direkt); sonst „Lied läuft seit mind. …“ (Server schickt bei unbekanntem Anfang, wann er das Lied zuerst gesehen hat); keine volle Leiste mit -0:00 mehr, wenn das Lied länger läuft als gedacht. „Jetzt im Radio“ lädt neu, statt bei „Schaue nach…“ hängen zu bleiben. „Beliebt bei Hörern“ erst ab 5 Liedern. „Sender aus welchen Ländern“ statt „Sender aus“. Ab 20.11. Weihnachts- statt Herbst-Playlists. Kinder-Hörspiele nur aus „Kinder und Familie“. Gleicher Sender in anderer Qualität nur einmal unter „Zuletzt gehört“.

- 27.11. abends: Gesamtprüfung (3 unabhängige Durchsichten + Nachprüfung, ~85 Punkte), kein Upload. Behoben u. a.: Neu-Verbinden im Funkloch und „wieder live nach Pause“ griffen nie (Player-Vergleich falsch), Liedzeit nach Jingle verloren, Stummschaltung blieb hängen, Werbung zu früh laut, Wecker-Ersatzton per Taste aus, Casten mit http-Sendern (falscher Sender/Stille), Lautsprecher weg = Pause statt laut am Handy, Schlaf-Timer-Ausblenden, Schlaflied-Lautstärke. Hit-Mix: Künstler-/Playlist-Mix spielt keine fremden Chart-Hits, Künstler nur im Künstler-Teil („ABBA – Dancing Queen“ ist kein Queen), verschiedene Lieder langer Künstlernamen nicht mehr „gleich“, unbekannter Liedanfang nicht mehr „zu lang“, Stumm bei Sprache max. 90 s, Serverausfall während des Mix, schnellere Sortierung. Liedanfang: erstmals gesehen = unbekannt (nicht „gerade angefangen“), Server-Uhr abgeglichen. App: altes angetipptes Lied überstimmt keine neue Wahl, Kinder-Modus bleibt bei Kinderradios, PIN zweimal + „PIN vergessen?“, Laden mit Fehler hängt nicht mehr, Zurück-Taste wie große Musik-Apps, Design folgt Handy, Wunschlied-Texte ehrlich („Bescheid sagen“), technische Texte ersetzt. Tests: sameSong-Fälle ergänzt.
- 27.11. abends: Leistung/Suche: Suche findet ganze Wörter und Wortanfänge (nicht mehr mitten im Wort, „up“ ≠ „Superstar“), zusammengeschrieben („acdc“), und wenn nichts passt mit kleinen Tippfehlern (ab 5 Buchstaben 1, ab 8 zwei; `MixLogic.searchMatches`, getestet). Laufende Titel werden über den Wort-Index im Hintergrund durchsucht. Vorschläge beim Tippen nach 450 statt 700 ms, Suchantworten 10 Min. gemerkt (weniger Netz und Serveranfragen). Klang-Erkennung im Hit-Mix mitten in Liedern mit bekannter Länge aus (Akku). Ohne Server mobil viel weniger Sender-Abfragen im Mix (12 statt 30 je 20 s, Genre 12 je 60 s) und bei großem ICY-Abstand nur ein Block.
- 27.11. 15:00: 1.0.177 (Stand wie 1.0.176: Gesamtprüfung + Suche/Leistung) in den internen + geschlossenen Play-Test hochgeladen (Betreiber hat freigegeben, dritter Upload des Tages).
- 27.11. nachmittags (nach Test von 1.0.177): Weiterschalten bringt nie mehr denselben Sender (auch nicht in anderer Qualität) oder das gerade gelaufene Lied (auch anders geschrieben); die letzten Lieder auch dann nicht, wenn Wiederholungen erlaubt sind. Sprecher/Werbung im Hit-Mix: viele Sender lassen den Liedtitel stehen – jetzt reicht „überwiegend Sprache“ über 8 s (mitten im Lied mit bekannter Länge 16 s, frühestens 45 s nach Liedbeginn), dann stumm und weiter (`SoundSense.mostlyTalk`). Liedende-Umschalten auch mit Anfang vom Server. Klang-Erkennung pausiert nur noch bis 70 % der Liedlänge. Liedzeit: Versatz „Server sieht den Wechsel früher, als man ihn hört“ wird je Sender gemessen (`Latency.kt`) und beim Einschalten eingerechnet; kurze Pause schiebt die Liedzeit mit; nach Neu-Verbinden zählt der nächste Titel nicht als selbst gehörter Anfang.
- 27.11. später Nachmittag (Betreiber: „bitte kontrolliere nochmal was ich alles bemängeln könnte“), kein Upload: Täglicher Auto-Upload am Morgen pausiert (`build.yml`, `schedule` auskommentiert). Kritische Durchsicht aus Nutzersicht (39 Punkte), behoben: rechts steht die Gesamtlänge des Lieds (3:22) statt Restzeit; Länge bekannt, Anfang nicht: Leiste ab „mind. 1:05“; Mix-Status („ich warte auf den nächsten“) im Untertitel; „Zurück“ im Player auch im Mix (`HitMix.canGoBack`); Weiter im Mix schaltet immer (notfalls anderer Sender der Richtung), Wiederholsperre 30 Lieder; keine Werbeanzeige, wenn hörbar Musik läuft; Werbung nur noch bei Sendern mit Liedtiteln gelernt; „Mix beendet – X läuft normal weiter“; Weiter nach einzeln getipptem Sender bleibt in der Richtung (`MixLogic.mainGenre`) bzw. bei Kindersendern; Kindermodus auch in Android Auto und nach freien Liedern; strengere Kinder-Podcast-Auswahl; Einschlafen nutzt Gute-Nacht-Geschichten; Archiv-Musik heißt jetzt `am:` (nicht mehr Hörspiel); Folgen neueste zuerst außer Serien (`itunes:type serial`, Hörbücher); Liedtitel in schöner Schreibweise; Quelle „HÖRSPIEL & PODCAST“ / „HIT-MIX“; Verlauf mit Sendername; Mix-Sender nicht in „Zuletzt gehört“; Texte (Lieder statt Songs, „Hit-Mix: X“, Wecker mit Bestätigung, Playlists ohne Doppelte, Deutsch statt Englisch, „Gute Laune“ = Pop). Prüfung mit echten Daten: `.github/workflows/sim.yml` + `tools/sim` (nur von Hand).
- 27.11. ~17 Uhr: Echte Daten (`sim.yml`): Sendernamen/Programme als Titel („RADIO BOB - Classic Rock“, „SUNSHINE LIVE - Techno“, „Rockland Radio - Neuwied“) zählen nicht mehr als Lied (`MixLogic.isProgramTitle`, Markennamen aller Sender in `LiveIndex.brands`). Liedanfang aus einem beim Abgleich gesehenen Wechsel (Lücke ≤ 150 s), auch wenn der Server ihn nicht kennt. Build 1.0.182 grün, nicht hochgeladen.
- 27.11. 21:25–21:55 (nach Server-Neustart mit Warteschlangen-Fix, Modus „frei“): 30-Minuten-Rock-Mix mit echten Daten: bei 247 von 345 Liedwechseln Anfang bekannt (197 vom Server, 50 von der App aus dem Abgleich geschätzt), 7 Lieder, keine Wiederholung, kein Sender doppelt, Einstieg im Mittel 45 s nach Liedbeginn (Simulation nur mit 1×/min Abgleich, die App fragt Genre-Sender zusätzlich selbst ab). Nur 11 Rock-Sender mit Titel (Server lief erst warm). Sim nutzt jetzt auch `isProgramTitle` („ROCK ANTENNE - Alternative“ war dort noch als Lied gewählt, in der App schon erkannt).
- 28.11.: Liedanfang genauer: Ende des vorigen Liedes (bekannter Anfang + Länge) gilt als Anfang des neuen, am Liedende alle 5 s nachsehen. `/sync` schickt als letzten Wert die Genauigkeit in s (±, -1 = unbekannt), `/now` und `/station` als `acc`. Live nach dem nächsten Neustart durch das Spiel.
- 28.11. früh (Betreiber: „Nur auf ne halbe Minute genau?“): Liedzeit nachgemessen (`tools/sim/src/Messen.kt`: 19 Sender, Titel im Datenstrom mitgelesen, Ton verworfen). Server-Anfang „genau“: im Mittel 19 s daneben (9/10 unter 58 s, ohne Richtung), Ursache Abfrage-Abstand bis 120 s. Selbst gehörter Wechsel am Handy: sekundengenau. Schätzung aus Abgleich-Zeiten war im Mittel 60–110 s zu spät → aus der App entfernt. Player zeigt „ca.“, wenn der Anfang vom Server kommt. Titel nur aus Nummern („9999999 - 9999999“) sind keine Lieder. Vorschläge an den Server-Thread: Ende des vorigen Liedes (Anfang + Länge) als neuen Anfang nehmen, am Liedende alle 5 s prüfen, Genauigkeit in /sync mitschicken. Build 1.0.190 grün, nicht hochgeladen.
- 28.11.: Spiel liefert jetzt lage.json mit updateErlaubt; radar-update hat um 8:18 selbst neu gestartet, KI läuft nur bei Bedarf. Messung 9:20: 208 von 666 Sendern mit genauem Anfang, Fehler im Median 35 s. Erster KI-Wunsch brauchte 24 s (Kaltstart) → ohne Aufwärmen, 30 min wach, 30 s Zeitlimit. Kernliste pendelte (462–1413) → Leistung wächst nur noch, wenn sie ausgeschöpft ist.
- 28.11.: Manche Statusseiten zeigen einen alten oder fremden Titel (Messung App-Test). Steht ein Titel über 9 min, prüft der Server ihn einmal am Datenstrom; weicht er ab, wird der Sender künftig nur noch über den Datenstrom abgefragt (`/health` → `nur_datenstrom`).
- 1.12. früh: Liedzeit nachgemessen (Server warm, Fix für hängende Titel aktiv): Server-Anfang mit acc ≤ 5 bei 33 Liedern immer ca. 23 s zu spät (9 von 10 unter 30 s, Streuung nur wenige Sekunden). App gleicht das aus: `Latency.DEFAULT_MS = -20 s` (Server-Verzug minus Handy-Puffer), je Sender lernt sie den eigenen Wert (Messbereich jetzt -45..45 s, vorher fielen alle Werte unter -15 s weg). Server soll den Verzug NICHT selbst abziehen (sonst doppelt). Ungenauere Angaben (acc > 5): Median 27 s. Noch offen: Sendernamen wie „NDR1 Niedersachsen - Die Musik meines Lebens“ werden nicht als Programm erkannt.
- 1.12. 5:30 (Berlin): 1.0.194 (Stand wie 1.0.193) in den internen + geschlossenen Play-Test hochgeladen (Betreiber: „Dann lade hoch“).
- 1.12.: Betreiber testete 1.0.194 in Android Auto: Titel springen, Knöpfe teils beide „vor“ plus Extra-Pfeil, teils kein Balken. Behoben in 1.0.195 (feste Vor/Zurück-Befehle, letzter Titel gemerkt bei Bild-Tausch, Balken ab „mind.“). Außerdem: Titel/Balken bleiben, wenn der Sender mitten im Lied Slogan oder leeren Titel schickt (heldTitle); alle Mixe schalten nach dem Umschalten bei reiner Sprache stumm und springen nach ~6 s weiter. Als 1.0.198 um 6:45 (Berlin) in internen + geschlossenen Test hochgeladen (Betreiber: „Ja“).
- 3.12.: Hit-Mix „Zurück“ überspringt Sender mit Werbung/Ansage und den laufenden Sender, keine doppelten Einträge (Betreiber: spielte immer dasselbe). Offen: Werbung in den ersten 25 s nach Weiter (Stream-Verzug, bewusst geduldet). Server-Idee: nur Änderungen senden, seltener abfragen bei Sendern ohne Hörer.
- 3.12.: Verlauf (letzte 5 Sender/Lieder) steht jetzt in der Wiedergabeliste vor dem laufenden Eintrag (App, Auto, Benachrichtigung); Antippen springt dorthin (HitMix.goBack). Bekannte Lieder werden schon über chartPlays/pop/rank bevorzugt. Ungetestet am Handy.
- 3.12.: Wiedergabeliste zeigt bis zu 30 kommende passende Hits (live neu berechnet, antippbar), Verlauf nur noch 3. Server scannt schon bis MAX_STATIONS (+DE/AT/CH) weltweit; die App holt bei WLAN bis 400, mobil 220 Sender selbst, wenn der Server fehlt.
- 3.12.: Casten: Verlauf und Zurück nehmen nur https-Sender (die 30er-Liste war schon gefiltert).
- 3.12.: 1.0.209 mit Betreibers Freigabe in internen + geschlossenen Test hochgeladen (Zurück-Fix, Wiedergabeliste 30, Verlauf, Casten https). Offen: Betreiber prüft am Handy.
- 3.12.: Knopf „Warteschlange“ im großen Player (nur im Hit-Mix, neben „Mix beenden“): zeigt Verlauf, Läuft jetzt, Als Nächstes; Antippen springt. In 1.0.209 gab es in der App noch keinen Einstieg (nur Auto/Benachrichtigung). Nicht hochgeladen.
- 3.12.: Mit Betreibers Freigabe zweiter Upload heute: Version mit Warteschlange-Knopf (Commit cf462b1) in internen + geschlossenen Test.
- 3.12.: Warteschlange füllt jetzt alle Stufen zusammen (bis 30, vorher oft nur 1), laufender Titel aus dem Player. Dritter Upload heute mit Betreibers Freigabe (Commit 0bc0d5b).
- 3.12.: Betreiber: Weiter am Lenkrad (Bluetooth) brachte „dasselbe Lied“ wieder. Wahrscheinlich dasselbe Lied von anderem Sänger/anders geschrieben: neue Sperre auf den Liedname (ohne Künstler) für die letzten 8 Lieder (HitMix.isNew/nameOnly). Offen: Start der App erst 5 s Werbung, dann ~10 s Stille (langsamer Sender beim Umschalten); Ursache nicht sicher.
- 3.12.: Vierter Upload heute mit Betreibers Freigabe (Commit f677f04, Liedname-Sperre). Rechtlich unverändert (kein Speichern/Weiterleiten, /relay und /mix aus, keine Liedtexte). Offen: Betreiber meinte „veröffentlichen“ – öffentliche Produktion nur nach Rückfrage.
- 3.12.: Kurze Vorab-Werbung (ab 4 s, wenn vorher Nicht-Musik-Titel kam) wird jetzt gelernt (bisher erst >10 s); Mix meidet solche Sender beim Start (Ads.likely/noAds). Nicht hochgeladen.
- 3.12.: Fünfter Upload heute mit Betreibers Freigabe (Commit fb2d7a8, kurze Werbung lernen). Nur Play-Test, nicht öffentlich.
- 3.12.: 4-s-Werbelernen zurückgenommen: Fehlalarm („Werbung · stumm“ bei laufendem Lied), weil Sendernamen-Titel am Anfang als Nicht-Musik zählen und das Lied nach dem Einschalten mitten im Lied kam. Wieder wie vorher (>10 s). Offen: gelernte Fehl-Werbung auf Betreibers Handy bleibt gespeichert (Sender lernen neu bei kurzem Start <6 s).
- 3.12.: Hit-Mix: ist der Player länger als ~6 s wegen Werbung/Ansage stumm (auch bekannte Vorab-Werbung), springt der Mix sofort zu einem anderen passenden Lied (HitMix.loop, mutedSince). Nicht hochgeladen; Uploads gesammelt nach Betreibers Ja.
- 3.12.: Hit-Mix merkt Sender, die gleich nach dem Umschalten (<45 s) Werbung/Ansage brachten (adBad, höchstens 2 Min., endet sobald neues Lied gemeldet; nur im Speicher). Klang-Pause-Erkennung (quietWithin) gab es schon; Lautstärke-Einbruch (rmsDb) noch offen. Nicht hochgeladen.
- 3.12.: Sechster Upload heute mit Betreibers Freigabe (Commit 74e6352: Werbe-Fix zurück, Springen bei Stumm, 2-Min-Sperre). Nur Play-Test.
- 3.12. abends: 1.0.223 hing bei „Verbinde“ (Endlosschleife: Springen bei Stumm feuerte, solange beim Verbinden noch stumm). Fix: nur wenn der Player wirklich spielt (READY), ≥10 s nach Sprung, höchstens 3 solche Sprünge in 2 Min. Nicht hochgeladen.
- 3.12. abends: Netzwechsel WLAN↔Mobilfunk: bleibt der Player danach bei „Verbinde“ (Puffern), wird nach 2,5 s und 7 s neu verbunden (PlaybackService.watchNetwork, lastNet). Nicht hochgeladen.
- 3.12. abends: Nischenlieder-Abwertung wieder entfernt (Betreiber: „Lasst uns froh und munter sein“ ist bekannt). Liedende: Umschalten 0,3 s vor Ende statt 1,2 s; leiser Ausklang zählt nur als Pause, wenn das Lied laut Länge fast vorbei ist (HitMix.planEndSwitch, quietNow). Nicht hochgeladen. Offen: Einstieg fast am Liedende ohne Balken (Anfang unbekannt).
- 3.12. abends: Siebter Upload heute mit Betreibers Freigabe (Commit bd77109: Verbinde-Schleife, Netzwechsel, Liedende genauer). Nur Play-Test.
- 4.12.: 1.0.228: (1) Mix-Start hing bei „Verbinde… / Suche passenden Sender…“: Suche jetzt höchstens 25 s, danach irgendein Musiksender (PlaybackService CMD_HITMIX + onSetMediaItems). (2) „*** Bayern 1 - Gehört ins Leben“ galt als Lied: Titel mit Zierzeichen vorn (***, ###, +++) sind kein Lied mehr (MixLogic.decorated). Nicht hochgeladen.
- 4.12.: Anruf/Sprachaufnahme: bei Audiofokus-Verlust (playbackSuppressionReason) schaltet der Mix nicht um und startet nichts (bisher holte p.play() beim Sender-Wechsel den Fokus zurück: Musik laut mitten im Diktat). Nicht hochgeladen. Auto-Start hing bei „Verbinde“: Suche jetzt max. 25 s.
- 4.12.: Sprache nach Liedende schneller erkannt: Titel muss nur noch 25 s (vorher 45 s) gestanden haben, Sprach-Fenster 6 s (vorher 8 s) bei unbekannter Länge (HitMix.talkNow). Nicht hochgeladen.
- 4.12.: Erster Upload heute mit Betreibers Freigabe (Commit 1973bdf: Start max. 25 s, *** kein Lied, Audiofokus, Sprache schneller). Nur Play-Test.
- 12.12.: Serverlast-Rechnung für 1.000/5.000/10.000 Nutzer (`docs/SERVERLAST.md`): hält, Engpass erst ab ~30.000+. Server: Deezer-Cover gedrosselt und Fehlerantwort nicht mehr als „kein Cover“ gemerkt, `/stations` kurz zwischengespeichert, `/verify` überspringt frisch geprüfte Sender, höchstens 3 wartende KI-Wünsche, Datenzähler nur echte Netzwerkkarten. Aktiv nach dem nächsten Neustart über radar-update.sh. App unverändert.
- 12.12.: Update-Hinweis in der App: bei Installation aus Google Play fragt die App (höchstens alle 12 h, still bei Fehlern/ohne Play) per Play In-App-Update (`com.google.android.play:app-update`) nach neuer Version und zeigt unten in der Liste „Neue Version verfügbar“ (flexibel, Hitradar läuft weiter), danach „Update bereit“ → Neustart. Nur Handy-Oberfläche, nichts im Auto. Nicht hochgeladen, nicht gebaut (Workflow prüft). Aurora/ohne Play: GitHub-Pfad wie bisher.
- 12.12.: Falsche Werbe-Stummschaltung am Start (Radio Xmas, wechselte stumm/laut): gelernte Werbedauer wurde schon bei >12 s bis zum ersten Titel gespeichert (langsamer Start), Stumm lief bei Klang-Wacklern wieder an. Fix: Dauer nur lernen bei echter Sprache/Werbetitel; nach 4 s Musik seit Senderwechsel nie mehr nach gelernter Dauer stumm (SoundSense.musicHeardSinceReset); Mini-Player zeigt dann kein „Werbung · stumm“. Falsch gelernte Altwerte heilen sich selbst (Start <6 s löscht). Noch nicht hochgeladen.
- 12.12.: Laufleiste im großen Player fehlte, wenn Server/Deezer keine Liedlänge kannten (nur „Lied läuft seit“). Jetzt Reserve: Covers.durationFallback (iTunes-Suche) setzt die Länge, dann erscheint die Leiste (mit „ca.“ bei ungenauem Start). Noch nicht hochgeladen.
- 12.12.: Hörer-Meldungen (kaum Serverlast, anonym, nur Sender/Titel/Zeit): `/start` (App hat Liedwechsel selbst gehört -> Server übernimmt sekundengenauen Anfang, nur wenn Titel passt, nicht Zukunft/>9 min, besser als bisher, bei Zweitmeldung ±20 s) und `/talk` (≥20 s Sprache/Werbung gehört -> Server markiert Sender 90 s; Sync-Zeile hat neues letztes Feld; Hit-Mix meidet ihn über noAds). Sync-Diff vergleicht jetzt Titel+Anfang+Genauigkeit+Sprach-Flag. Server-Änderung läuft über den Workflow „Server aktualisieren“ (radar-update.sh). Noch nicht hochgeladen.
- 12.12.: Verkehr/Nachrichten/Wetter als reiner Titel („*** Verkehr“) wird in der normalen App wie Werbung behandelt (stumm bis nächstes Lied, meldet Sprache an Server); mit Android Auto verbunden (carConnected) bleibt es hörbar. Senderanfang: Sprache ≥5 s ohne Titel schaltet auch bei Sendern stumm, die schon Liedtitel geschickt haben oder wo Hörer Sprache melden (Antenne-Bayern-Vorwerbung). „Sendername - Programm“-Titel allein ist kein Werbe-Signal (läuft auch bei Musik). Noch nicht hochgeladen.
- 12.12.: Verkehr im Auto nur für eigene Region (Verkehr.kt): Bundesland in Einstellungen wählen oder ungefährer Standort (ACCESS_COARSE_LOCATION, letzter bekannter Standort, nächstes Bundesland-Zentrum, nur lokal gespeichert, nie gesendet). Ohne beides keine Verkehrsmeldungen. Ordner „Verkehr in deiner Region“ zeigt nur passende Sender; Verkehr-Titel auf fremden Sendern im Auto stumm. Nachrichten-Bereich (news:) unverändert. PRIVACY.md erweitert (Standort, Hörer-Meldungen, iTunes). Play-Datensicherheit bleibt gleich, solange Standort das Gerät nie verlässt (Server-Meldungen enthalten keinen Standort). Noch nicht hochgeladen.
- 12.12. spätabends: „mind. 0:40“ (MANGORADIO) war kein Fehler der Zeit, sondern nur die Untergrenze (seit Einschalten gehört, Liedanfang unbekannt); wirkte aber wie echter Stand. Jetzt: Punkt der Leiste ausgeblendet, Text „mind. 0:40 … bis 3:39“. Echte Leiste mit Punkt nur bei bekanntem Anfang (Server genau oder Hörer-Meldung). Noch nicht hochgeladen, frühestens morgen mit Betreibers Freigabe.
- 12.12. spät: Liedlänge fehlte bei „Paul Young - I'm Gonna Tear Your Playhouse {1984}“: Zusätze ({1984}, (Remastered), [Live], „- Radio Edit“) werden vor der Suche entfernt (Covers.stripAddons); Sender kürzt Titel oft -> lockerer Treffer (alle Sender-Wörter ≥2 Wörter im Deezer-/iTunes-Titel + Künstler passt). Server-Treffer ohne Cover führt nicht mehr zu „kein Cover“, sondern zur lokalen Suche. „mind.“-Zustand: Punkt ausgeblendet (nur Untergrenze). Noch nicht hochgeladen, frühestens morgen mit Betreibers Freigabe.
- 12.12. spät: Titel-Zusätze zentral in TitleClean.strip (mit Tests TitleCleanTest): {Jahr}/(…)/[…], „- Remastered/Radio Edit/Live/Mono/Club Mix/Original Mix …“ hinter dem zweiten Strich, Taylor's Version, feat. im Titelteil, Präfixe (*** / Jetzt: / NP:), „| Sender“, URLs/Hashtags. Umgekehrte Reihenfolge, Groß/Klein, Akzente, „The“ lösen die wortbasierten Vergleiche schon. Noch nicht hochgeladen.
- 13.12.: „*** NDR 2 - ndr.de/ndr2“ wurde als Titel angezeigt: jetzt zeigt der Player dann den Sendernamen (MixLogic.isStationTag; Verkehr/Nachrichten-Titel bleiben sichtbar). Cover kam spät, weil der Sender nach Werbung erst spät einen Liedtitel schickt (bis dahin Senderkennung); Cover-Suche startet erst mit dem echten Titel. Noch nicht hochgeladen.
- 13.12.: Mehr Sender/Erkennung geprüft (Betreiber: Ja zu Server-Entlastung): Alle ~10–16 k Sender sind schon suchbar, nur der Kern wird oft abgefragt (Rest alle 10–120 min) – Last hängt am Spiel-Limit, nicht an der Listengröße. Neu: meldet ein Hörer den Liedstart (/start), fragt der Server den Sender 45 s lang nicht selbst ab (`crowd_seen`). Pausen-Erkennung über Pegel gab es schon (`quietWithin`/`isGap`). Wirkt nach dem nächsten radar-update. Nicht hochgeladen.
- 13.12.: Suche findet jetzt alle ~50.000 radio-browser-Sender: `/stations` fragt bei <8 eigenen Treffern radio-browser direkt nach dem Namen (30 Min. gemerkt, max. 1 Anfrage/s, Sperrliste, keine Titelabfrage = kaum Last). Wirkt nach nächstem radar-update, App unverändert.
- 13.12.: Meldungen „mehr Werbe“ (Antenne Thüringen/Ella Radio, Titel blieb während Werbung stehen): Ursache wahrscheinlich Stromspar-Regel midSong (Klang-Erkennung aus zwischen 40 s und 70 % des Liedes bei bekannter Länge). Jetzt bleibt sie auf Sendern an, wo zuletzt Sprache mitten im Programm gehört wurde (30 min, nur Sitzung) oder andere Hörer das melden (Radar.talking). Werbe-Fix vom 12.12. schwächt nur das Stummschalten nach gelernter Vorab-Dauer ab (erst nach 4 s Musik). Noch nicht hochgeladen.
