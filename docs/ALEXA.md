# Hitradar auf Alexa

Benutzerdefinierter Alexa-Skill (Deutsch). Der Server (`/alexa` in `server/radar.py`) antwortet nur mit der Sender-Adresse;
Alexa spielt den Sender **direkt** vom Sender (nichts über unseren Server, nichts gespeichert). Prüfung der Amazon-Signatur ist eingebaut.

Sprechen: „Alexa, starte Hit Radar“ (Hit-Mix), „…spiel Last Christmas“, „…spiel SWR3“, „…starte Weihnachts Mix“, „Alexa, weiter“ (anderer Sender).

## Einrichten (einmalig, Betreiber, am Handy im Browser)
1. developer.amazon.com/alexa/console/ask öffnen (Desktop-Ansicht), mit dem Entwicklerkonto anmelden.
2. „Skill erstellen“: Name „Hit Radar“, Sprache **Deutsch (DE)**, Typ **Musik & Audio**? → nein: **Andere**, Modell **Benutzerdefiniert**, Hosting **Eigenen Endpunkt bereitstellen**. Vorlage „Von Grund auf“.
3. Links „JSON-Editor“: Inhalt von `alexa/interaction-model-de.json` (Raw-Link im Repo) einfügen, „Modell speichern“ → „Modell erstellen“.
4. „Schnittstellen“: **Audio Player** einschalten, speichern.
5. „Endpunkt“: HTTPS, Standardregion `https://130-61-78-232.sslip.io/alexa`, Zertifikat: „…von einer vertrauenswürdigen Zertifizierungsstelle“. Speichern.
6. Tab „Test“: „Entwicklung“ einschalten. Danach geht der Skill auf allen Echos mit demselben Amazon-Konto.
Veröffentlichen (Zertifizierung) ist nicht nötig für den eigenen Gebrauch.

## Grenzen
- Nur Sender mit https-Adresse. Hit-Mix auf Alexa: beim Fehler oder auf „Weiter“ nächster passender Sender (kein Zusammenschneiden).
- Kein Ende-Signal bei Liedende; Alexa spielt den Sender einfach weiter.
