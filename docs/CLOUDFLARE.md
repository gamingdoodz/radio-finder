# Cloudflare vor den Server (Schutz vor Flut-Angriffen)

Stand 23.12.2026. Noch NICHT umgesetzt.

## Wichtig
- Cloudflare (Gratis-Tarif) schützt nur eine **eigene Domain**, deren Nameserver bei Cloudflare liegen.
  `hitradar.duckdns.org` geht **nicht** (DuckDNS-Namen kann man nicht über Cloudflare führen).
- Eine eigene Domain kostet ca. 1–10 € pro Jahr (z. B. .de/.xyz). Das ist der einzige Kostenpunkt. Betreiber muss entscheiden.
- Cloudflare-Tunnel ohne Domain (trycloudflare) hat wechselnde Adressen und taugt nicht für die App.

## Schritte (Betreiber, am Handy möglich)
1. Domain kaufen (z. B. bei Porkbun/INWX), z. B. `hitradar.example`.
2. Bei cloudflare.com kostenlos anmelden, Domain hinzufügen, Nameserver beim Domain-Anbieter auf die von Cloudflare ändern.
3. DNS: `api` (A) → `130.61.78.232`, Wolke **orange (Proxy an)**. SSL/TLS: **Full**.
4. Cloudflare-Port 8080 wird unterstützt (HTTPS-Proxy-Ports: 443, 2053, 2083, 2087, 2096, 8443). Darum Caddy zusätzlich auf 8443 für die neue Domain stellen (Caddyfile ergänzen) oder 443 nehmen.
5. Cloudflare: Sicherheit → WAF → Rate-Limiting-Regel (gratis: 1 Regel), "Bot Fight Mode" an, "Under Attack" nur im Notfall.
6. In `config/servers.json` die neue Adresse **vor** duckdns eintragen (duckdns bleibt Ersatz). Neuer App-Build nötig.
7. Oracle-Firewall (Ingress) danach nur noch von Cloudflare-IP-Bereichen erlauben (cloudflare.com/ips), dann ist der Server nicht mehr direkt angreifbar.

## Schon vorbereitet
- `server/radar.py` nimmt für die Rate-Begrenzung `CF-Connecting-IP`, sonst `X-Forwarded-For`.
  (Erst nach Schritt 7 sicher, weil sonst jemand die Kopfzeile direkt am Server fälschen könnte.)
