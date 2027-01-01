# Hitradar ohne Claude betreiben

> Repo privat stellen: siehe docs/PRIVAT.md (APK-Link dort).

Für Betreiber oder jede andere KI/Person. Nur Namen von Geheimnissen, nie Werte. Stand: 22.12.2026. Mehr Details: `docs/PROJEKT.md`.

## Regeln (immer)
- Alles kostenlos. Keine Geheimnisse ins Repo oder in Protokolle.
- Radio nie speichern, weiterleiten oder zusammenschneiden. Keine Liedtexte ohne Lizenz.
- Commits als `gamingdoodz <gamingdoodz@users.noreply.github.com>`, ohne Co-Authored-By- oder Sitzungszeilen (Workflow „Prüfregel Commit-Texte“ prüft das).
- Vor dem Ändern: `git fetch`, dann `git rebase origin/main` (main wurde einmal neu geschrieben, kein einfaches `git pull`).
- Kleinste Änderung, die das Problem löst. Tests bleiben.

## Geheimnisse (GitHub → Settings → Secrets → Actions)
| Name | Wofür |
|---|---|
| `DIAG_TOKEN` | Diagnosen vom Server lesen |
| `PLAY_SERVICE_ACCOUNT_JSON` | Upload in Google Play |
| `UPLOAD_KEYSTORE_B64`, `UPLOAD_KEYSTORE_PASSWORD` | App signieren |
| `SERVER_KEY` | SSH-Zugang für „Server aktualisieren“ |
| `HF_TOKEN` | Hugging-Face-Spiegel (deploy-hf.yml, optional) |

Fehlt eines, schlägt der jeweilige Workflow mit einer klaren Meldung fehl.

## 1. Diagnosen holen
Nutzer senden anonym „Mehr → Diagnose → Senden“. Der Server hält sie 14 Tage.
1. GitHub → Actions → **Diagnosen holen** (diag.yml) → Run workflow.
2. Im Lauf den Block zwischen `=== DIAGNOSEN ===` und `=== ENDE ===` kopieren.

## 2. Diagnosen auswerten (mit beliebiger KI, z. B. ChatGPT, Gemini)
Zeilenformat: `Uhrzeit | Grund | Sender: Titel | Sekunden von Länge | Ton | stumm | WLAN/mobil | Titel vom Sender/geschätzt | Sekunden auf dem Sender`
- Grund: warum die App gewechselt oder stumm geschaltet hat (z. B. „Sprache gehört“, „Sender kaputt“, „Lied laut Länge vorbei“, „Titel ist kein Lied mehr“, „stumm seit …“, „Liedende …“, „Vorhören …“).
- Ton: was die Klangerkennung hörte (Musik, Sprache, Stille).
- „Regler: …“ steht in der Diagnose: aktuelle Werte (Sprache, Schonfrist, Sperre, Live-Karten ab, Sprache überspringen).

**Prompt-Vorlage** (Diagnose darunter einfügen):

> Du wertest Diagnosen der Android-App Hitradar aus (Hit-Mix aus Live-Radio; die App schaltet bei Werbung/Moderation stumm und wechselt Sender). Jede Zeile ist ein Wechsel: Uhrzeit | Grund | Sender: Titel | gespielte Sekunden von Liedlänge | Tonerkennung | stumm | Netz | Titelquelle | Sekunden auf dem Sender. Zähle die Gründe. Finde Muster: zu viele Wechsel wegen „Sprache gehört“ bei laufender Musik (Erkennung zu streng), zu viel Werbung, die durchkommt (zu gelassen), Sender, die oft kaputt sind, zu lange Stummzeiten, Wechsel mitten im Lied. Empfiehl Werte für: talk (0 sehr gelassen bis 4 sehr streng, Standard 2), grace (Schonfrist am Senderanfang in s, 0–20, Standard 8), ban (Sperrdauer eines Senders in Min, 1–10, Standard 5), liveleft (Live-Karten erst ab so vielen Sekunden Restzeit, 30–180, Standard 90). Ändere nur Werte mit klarem Beleg in den Daten und begründe kurz. Gib das Ergebnis als JSON-Block `"regeln": {…}` aus.

Wenig Daten (unter ca. 10 Diagnosen) → nichts ändern.

## 3. Werte und Not-Aus ändern (hitradar-schalter)
Das ist der Schalter für die **App auf den Handys** (`aus`, `drossel`, `meldung`, `quellen`, `regeln`). Den **Dienst auf dem Server** an/aus schaltet die gemeinsame Serververwaltung (Abschnitt „Server-Schalter“ unten). Beides ist getrennt: `schalter.json` bleibt nötig.
Öffentliches Repo `gamingdoodz/hitradar-schalter`, Datei `schalter.json` (nur Betreiber kann schreiben). Am Handy: Datei öffnen → Stift → ändern → „Commit changes“. Greift bei allen Nutzern nach spätestens ca. 20 Minuten. Fehlt die Datei, läuft die App normal.
```json
{ "aus": false, "meldung": "Hitradar ist vorübergehend nicht verfügbar.", "drossel": 0,
  "regeln": { "talk": 2, "grace": 8, "ban": 5, "liveleft": 90 } }
```
- `aus: true` = App ganz aus (zeigt `meldung`). `drossel: 1` = Server-Abfragen 3x seltener. `drossel: 2` = Server-Funktionen aus, Radio läuft.
- `regeln` gilt für Nutzer mit Regler auf „Automatisch“ (Standard). Fehlt ein Wert, gilt der Standard. Wertebereiche siehe oben.
- Zurückstellen: Werte wie im Beispiel.

## 4. App bauen und hochladen (geschlossener Test)
Workflow **App bauen** (build.yml): führt Tests aus, baut APK + AAB, 16-KB-Prüfung, legt einen Release an und lädt in den Play-Test `alpha` hoch.
- Von Hand: Actions → App bauen → Run workflow. Das lädt hoch.
- Per Commit auf `main`: lädt nur hoch, wenn die Commit-Nachricht `[play]` enthält. Sonst nur bauen.
- Pflicht vor Upload: oberster Titel „Version 1.0.N“ in `Changes` (`Playlists.kt`) muss zum Build passen (höchstens 30 Builds alt), sonst bricht der Lauf ab. Bei neuen Funktionen dort eintragen.
- Vor größeren Änderungen: Workflow **kompilieren** (Tests + Debug-Build) laufen lassen; `e2e.yml` fängt Kompilierfehler nicht.
- Nach dem Upload prüft Google (Stunden bis Tage). Stand ansehen: Workflow **Play-Status ansehen**.
- Google-Tageslimit: wenige Uploads pro Tag, nicht mehrfach hintereinander.
- Play Console (Tester, Store-Text, Datenschutz-URL) macht Betreiber im Browser. Datenschutz steht in `PRIVACY.md` (Platzhalter für den Namen, Seite wird in hitradar-schalter beim Ausliefern gefüllt); Kopie `DATENSCHUTZ.md` im Repo hitradar-schalter mitpflegen.

## 5. Server pflegen
Server (Oracle, Hitradar-Dienst `radar`, davor Caddy) teilt sich die Maschine mit dem Spiel **Valdrakor**. Das Spiel hat immer Vorrang.
- Update: Push nach `server/**` auf `main` startet **Server aktualisieren** (deploy-server.yml) oder von Hand starten. Das ruft `server/radar-update.sh` auf (auch stündlich per cron).
- Das Skript meldet dem Spiel „update“, wartet (höchstens 25 Min.) auf `updateErlaubt`, startet dann `radar` neu und meldet „leicht“. Klappt es nicht, bleibt der Neustart vorgemerkt, der nächste Lauf versucht es wieder.
- radar läuft seit 28.12. als Benutzer `hitradar` (kein root) im Ordner `/opt/hitradar`; `radar-update.sh` kopiert den Code dorthin (`/root/radio-finder` nur zum Holen). Daten (`*.json`) liegen jetzt dort. Rückweg bei Problemen: `/etc/systemd/system/radar.service.vor-nonroot` zurückkopieren.
- **Nie** `systemctl restart radar` von Hand. **Nie** Valdrakor-Dateien oder Drosseldateien (`/etc/systemd/system/radar.service.d/`) anfassen. Nur Hitradars eigene Dienste.
- Last niedrig halten (Vorgaben vom Spiel: ca. 40 % eines Kerns, RAM ca. 1.200 MB). Zahlen: `docs/SERVERLAST.md`.
- Hinweise vom Spiel: `/run/serverabsprache/hinweise/hitradar.json`, Einträge mit `"prio":"wichtig"` als Aufgabe übernehmen.
- Überwachung: Workflow **Server überwachen** (alle 2 Std.) öffnet bei Ausfall ein Issue, das Betreiber per Mail erreicht.
- Zeigt `/health` Ausfall und der Server lässt sich nicht retten: `drossel`/`aus` im Schalter setzen (Abschnitt 3), dann in Ruhe reparieren. (Den Server selbst pausieren geht über die Serververwaltung, nicht über diese Datei.)
- Server-Skripte dürfen keine Geheimnisse ausgeben (Workflow „Prüfregel Geheimnisse“ prüft: kein `set -x`, `env`, `printenv`, `.env` anzeigen, `docker inspect`).

## 6. Rechts-Check
Workflow **Rechts-Check** läuft monatlich (1., 7:20 UTC) und vergleicht Bedingungsseiten der genutzten Dienste mit `docs/rechts-hashes.txt`. Ändert sich eine Seite, entsteht ein Issue (Mail an Betreiber).
1. Issue lesen, geänderte Bedingungen prüfen: ist die Nutzung (nicht-kommerziell, Link/Quelle, kein Offline-Speichern bei freier Musik, keine Aufzeichnung von Radio) weiter erlaubt?
2. Erlaubt: neuen Hash übernehmen (Datei `docs/rechts-hashes.txt` in der Zeile des Dienstes ersetzen), Issue schließen.
3. Nicht mehr erlaubt: Funktion per `aus`/`drossel` abschalten oder Code entfernen, neue Version hochladen, `PRIVACY.md` anpassen.
„nicht abrufbar“ im Lauf = Seite prüfen, ob sie umgezogen ist.

## 7. Wenn Betreiber nichts mehr zahlt
Alles oben läuft mit GitHub (kostenlos), Google Play (Entwicklerkonto, einmalig bezahlt) und dem Server. Ohne Claude bleibt: Diagnosen mit anderer KI auswerten (Abschnitt 2), Werte im Schalter setzen (3), bei Bedarf Code-Änderungen von einer KI oder einem Menschen nach dieser Anleitung machen lassen (Regeln oben, Tests müssen grün sein). Die App selbst läuft ohne Eingriffe weiter.

## Not-Aus je Quelle
In `hitradar-schalter/schalter.json` Feld `"quellen"` anlegen, z. B. `"quellen": {"jamendo": false}`: nur diese Quelle ist aus, Rest läuft. Namen: jamendo, archive, verkehr, lautfm, deezer, audius, itunes, radiobrowser. Zurück: `true` oder Eintrag löschen. Bei Rechts-Check-Issue zuerst betroffene Quelle so abschalten, dann prüfen. Nur Betreiber ändert die Datei.

## Server-Schalter (gemeinsame Serververwaltung)
Die Verwaltung auf dem Server kann Hitradars Dienst (radar) pausieren oder ausschalten, je App ein Schalter. Sie legt dazu `/var/lib/hofmeister/marken/hitradar.json` an (`{"v":1,"zustand":"pause"|"aus","seit":ms,"bis":ms}`, `bis` 0 = ohne Ende). Solange die Marke gültig ist: radar startet nicht (`hitradar-darf`, systemd ExecCondition), `radar-update.sh`/cron enden still, Updates bleiben vorgemerkt, der Monitor öffnet bei der Wartungsseite (503) kein Issue. Marke fehlt, kaputt oder abgelaufen: Hitradar läuft normal. Wieder an: Verwaltung löscht die Marke und startet. Die Marke wird nur gelesen, nie von Hitradar geändert.

## Langzeit: was still ablaufen kann (Stand 1.1.2027)
- **GitHub-Zeitpläne:** In einem öffentlichen Repo schaltet GitHub Zeitpläne (Server überwachen, Rechts-Check) nach 60 Tagen ohne Repo-Aktivität ab. Der Workflow „Zeitpläne am Leben halten“ (keepalive.yml, monatlich, Datums-Commit in `docs/keepalive.txt` auf main) verhindert das. Falls doch etwas steht: in Actions die Workflows wieder einschalten.
- **Kein automatischer Upload:** Der Zeitplan in build.yml ist aus. Neue Version nur von Hand (Abschnitt 4).
- **targetSdk:** App steht auf 36. Google verlangt jährlich ein neueres Ziel, voraussichtlich ab Aug. 2027 (Play Console → Hinweise prüfen). Dann `targetSdk`/`compileSdk` in `app/build.gradle.kts` anheben, Workflow „kompilieren“ laufen lassen, hochladen.
- **Regler:** Ohne Auswertung bleiben die Werte in `schalter.json` unverändert. Das ist in Ordnung.

## Checkliste Betreiber (ohne Claude)
- [ ] Ablauf prüfen: Upload-Schlüssel, Play-Service-Konto, Secrets (Kopie der Schlüssel sicher aufbewahren).
- [ ] Play Console: Produktionsfreigabe, Datenschutz-/Store-Angaben, Google-Mails an eine gelesene Adresse.
- [ ] DuckDNS-Konto aktiv halten; Server-Zugang (SSH-Schlüssel) sichern; Caddy-Zertifikat auf :8080 einmal prüfen.
- [ ] Alle paar Wochen: in Actions prüfen, dass „Server überwachen“ und „Zeitpläne am Leben halten“ noch laufen; Issues lesen (Monitor, Rechts-Check).
- [ ] Probelauf mit fremder KI: Diagnosen holen → auswerten → `schalter.json` setzen.
