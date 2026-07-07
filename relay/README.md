<h1>Salam companion relay<a href="https://islamware.cybertopia.xyz"><img align="right" src="https://islamware.cybertopia.xyz/badges/c-cpp-java-js-go-rust.svg" alt="// ISLAMWARE"></a></h1>

A small WebSocket bridge that pairs a Salam browser companion with the Salam
Android app when the two cannot reach each other directly (mobile data, hostile
NATs, browser hosted on a remote webserver). The relay is a dumb byte pipe:
all confidentiality and integrity is provided by the X25519 + NaCl `secretbox`
session keys negotiated end-to-end above it.

For multi-process / nginx-routed deployments see [SCALING.md](SCALING.md).

## Quick start

```bash
npm ci
node server.js
```

Defaults: listens on `127.0.0.1:8080`, accepts any JID (open relay), no Origin
restriction. Suitable for local testing — see "Production checklist" below
before exposing it.

## Configuration

All configuration is via environment variables. None are required.

| Variable | Default | What it does |
| --- | --- | --- |
| `PORT` | `8080` | TCP port to bind. |
| `HOST` | `127.0.0.1` | Bind address. Loopback by default — set `0.0.0.0` only if no reverse proxy is in front. A non-loopback bind logs a warning at boot. |
| `ALLOWED_FILE` | `./allowed_domains.txt` | Path to the JID/domain whitelist. One entry per line; `domain.tld` allows any user on that domain, `alice@strict.org` allows only that bare JID. `#` starts a comment. Reloaded on edit (5 s poll) and on `SIGHUP`. Empty file = open relay (warning). |
| `PINNED_FILE` | `./pinned_identities.json` | Path to the TOFU identity pin store. Auto-created; rewritten on every new pin. Delete it to forget all pinned `(sid → identity)` mappings (forces re-pair). |
| `TRUSTED_PROXIES` | `127.0.0.1,::1` | Comma-separated IPs whose `X-Forwarded-For` header is honored. Loopback is always trusted; extra entries are added on top. Used for both client-IP logging and the per-IP socket cap. |
| `ALLOWED_ORIGINS` | unset (allow all) | Comma-separated `Origin` values (`https://chat.example.com`, no trailing slash). When set, browser WS upgrades from other origins get HTTP 403 at handshake. Native clients (no `Origin` header) are always accepted. Unset triggers a boot warning. |
| `MAX_PAYLOAD_BYTES` | `4194304` (4 MiB) | WebSocket per-frame size cap. Caps the `ws` library's 100 MiB default to limit memory damage from compressed payload abuse. |
| `MAX_HELLO_BYTES` | `4096` | Per-frame size cap applied specifically to the hello (first message after handshake). |
| `MAX_SOCKETS_PER_IP` | `32` | Maximum concurrent WS connections from one client IP. Counted using the XFF-aware peer IP. Excess connections get HTTP 429 at the upgrade. |
| `MAX_SESSIONS` | `10000` | Maximum concurrent paired sessions on the relay. Excess sessions get `relay_full`. |
| `PAIRING_TTL_MS` | `120000` | Time a half-open session may wait for its peer to join. Reset on any activity from the waiting side, so an actively-used QR isn't reaped mid-scan. |
| `RECONNECT_GRACE_MS` | `300000` | Window in which one side may rejoin after a transient drop without forcing the peer to tear down. |
| `HEARTBEAT_MS` | `15000` | WS-level ping/pong interval. A peer that misses one pong cycle is terminated, which fires `peer_gone` to the surviving side. |
| `TOFU_ENFORCE` | unset | When `1`, identity-key rotation on a known `sid` is a hard reject (`identity_changed`). Default behaviour is to auto-rotate the pin and log a warning — friendlier to APK reinstalls and intentional re-pairs. Set to `1` after all your devices have settled their pins. |
| `LOG_DEBUG` | unset | Set to `1` to print raw JIDs and IPs in logs instead of the per-process keyed hashes. Use temporarily when investigating a specific session. Can also be flipped at runtime: `SIGUSR1` turns it on, `SIGUSR2` back off — no restart, no lost sessions. |

## Security architecture

The relay's job is bridging — it intentionally cannot read application payloads
because everything above the bridge is end-to-end encrypted. The protections
below address operational risks of the bridge itself, not the payload
confidentiality (which is the responsibility of the pairing crypto in the
phone and browser code).

### Transport

Bind defaults to `127.0.0.1`. Terminate TLS in front of the relay (nginx,
Caddy, Traefik) — never expose the plaintext WS publicly, because the phone's
JID and the `paired` envelope's public key cross the wire in cleartext.

### Whitelist

`ALLOWED_FILE` restricts which JIDs / JID-domains are allowed to claim the
"phone" role for a session. Browser-role connections are not whitelisted (their
authorization comes from possessing the QR's session key).

An empty whitelist makes the relay open to all JIDs. A boot warning is logged
in that mode.

### Identity pinning (TOFU)

On WebSocket open the relay sends a 32-byte `challenge` nonce. The phone hello
must include its long-lived Ed25519 public key and a signature over the nonce.
On the first authenticated hello for a given `sid`, the `(sid, jid,
identityKey)` triple is pinned to `PINNED_FILE`.

Subsequent connects for that `sid` are checked against the pin. By default
(`TOFU_ENFORCE` unset) a key change is **auto-rotated** with a `[pin]
auto-rotated …` warning in the log — this matches the common legitimate cases
(APK reinstall wipes the identity key from SharedPreferences, user deleted the
session on the phone and re-paired). Set `TOFU_ENFORCE=1` to switch to **hard
reject** mode, where any key mismatch is closed with `identity_changed`.
Recommended once your fleet is paired and stable.

This is a defense-in-depth layer: even if an attacker steals an active `sid`
they cannot impersonate the paired phone without the private key.

### Origin allowlist

`ALLOWED_ORIGINS` restricts which browser-page origins may open a WS to the
relay. This prevents drive-by pages from squatting on the browser slot of
known `sid`s (which would produce `browser_already_present` and starve real
users). Native clients are exempt because they don't send an `Origin` header.

### Generic rejection reasons

All phone-side rejections (whitelist miss, missing or invalid signature, pin
mismatch, bad JID shape) collapse to a single `hello_rejected` reason on the
wire. The specific cause is in the server log only. This prevents an
unauthenticated attacker from enumerating the whitelist or distinguishing
pinning errors from signature errors.

Structural errors (`invalid_hello_json`, `invalid_hello_fields`, `invalid_sid`,
`sid_routing_mismatch`, `hello_too_large`) keep their specific reasons —
they're not whitelist-fingerprinting vectors.

### Resource caps

| Cap | Default | Notes |
| --- | --- | --- |
| WS frame size | 4 MiB | Below `ws`'s 100 MiB default; protects against compressed payload abuse. |
| Hello size | 4 KiB | Tighter cap for the unauthenticated hello specifically. |
| JID length | 256 chars | Hard-coded. |
| Sockets per IP | 32 | Concurrent. Honors XFF when source is in `TRUSTED_PROXIES`. |
| Total sessions | 10 000 | Concurrent paired-or-pairing sessions. |
| Pairing TTL | 120 s | Time a half-open session may wait for its peer to arrive. Reset on activity from the waiting side. Tunable via `PAIRING_TTL_MS`. |

### Forwarded-IP handling

`X-Forwarded-For` is only honored when the immediate peer is in
`TRUSTED_PROXIES`. Otherwise the socket-level address is used. This prevents
a client from forging its own logged IP or bypassing the per-IP cap.

### Process safety

The relay installs `uncaughtException` and `unhandledRejection` handlers that
log the error and exit with code 1. Run under a supervisor (systemd, pm2,
docker `restart=always`) so a transient bug brings up a clean process instead
of leaving the relay in a half-broken state.

### Log hygiene

JIDs and IPs are hashed in logs with a per-process random HMAC key (10 hex
chars, e.g. `~a1b2c3d4e5`). The key rotates on every restart, so old logs
cannot be correlated against new ones. `LOG_DEBUG=1` disables hashing for ad
hoc investigation.

## Production checklist

Before exposing the relay to the public internet:

1. Put a TLS terminator in front (nginx/Caddy/Traefik) and keep `HOST=127.0.0.1`.
2. Populate `allowed_domains.txt` with the JIDs / domains that may use the relay.
3. Set `ALLOWED_ORIGINS` to the browser-page origin(s) you actually host.
4. Set `TRUSTED_PROXIES` if the terminator runs on a different host than the
   relay (loopback is trusted by default).
5. Run under a supervisor with auto-restart.
6. Leave `LOG_DEBUG` unset.

## Reverse proxy (nginx)

Single-process deployment, TLS terminated by nginx on the same host as the
relay. For multi-worker setups (consistent-hash routing by `sid`) see
[SCALING.md](SCALING.md), which builds on this server block.

The `map $http_upgrade $connection_upgrade { … }` directive must sit at the
`http {}` level — drop it in `/etc/nginx/conf.d/companion-upgrade.conf` and
include the `server {}` blocks below in `sites-available/`.

```nginx
# /etc/nginx/conf.d/companion-upgrade.conf
map $http_upgrade $connection_upgrade {
    default upgrade;
    ''      close;
}
```

```nginx
# /etc/nginx/sites-available/companion-relay
server {
    listen 80;
    listen [::]:80;
    server_name relay.example.com;
    location / { return 301 https://$host$request_uri; }
}

server {
    listen 443 ssl;
    listen [::]:443 ssl;
    http2 on;
    server_name relay.example.com;

    ssl_certificate     /etc/letsencrypt/live/relay.example.com/fullchain.pem;
    ssl_certificate_key /etc/letsencrypt/live/relay.example.com/privkey.pem;
    ssl_protocols TLSv1.2 TLSv1.3;

    # Local health probe — leave unauthenticated, the relay only returns "ok".
    location = /health {
        proxy_pass http://127.0.0.1:8080/health;
        access_log off;
    }

    # The WebSocket endpoint. The relay accepts /relay (plus /health) only;
    # anything else 404s upstream, so we don't bother proxying it.
    location = /relay {
        proxy_pass http://127.0.0.1:8080;
        proxy_http_version 1.1;
        proxy_set_header Upgrade           $http_upgrade;
        proxy_set_header Connection        $connection_upgrade;
        proxy_set_header Host              $host;
        proxy_set_header X-Real-IP         $remote_addr;
        proxy_set_header X-Forwarded-For   $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;

        # WebSockets are long-lived. Without these nginx tears bridges down
        # after the default 60 s — shorter than `RECONNECT_GRACE_MS`, which
        # would cause spurious "Reconnecting" flaps on the phone side.
        proxy_read_timeout 1d;
        proxy_send_timeout 1h;
        proxy_buffering off;
    }

    location / { return 404; }
}
```

Key points:

- `proxy_pass http://127.0.0.1:8080;` (no trailing path) passes the original
  request URI through, so the `?sid=…` query string the phone appends survives
  to the upstream — the relay's `sid_routing_mismatch` check relies on it.
- `Connection: $connection_upgrade` is required because `Connection` is a
  hop-by-hop header; the `map` only emits `upgrade` when the client actually
  asked for a WebSocket upgrade.
- `proxy_buffering off` so server-pushed frames (`peer_gone`, `bridged`,
  delete queue drains) aren't held in nginx until a buffer fills.
- The relay's per-IP cap already trusts `127.0.0.1`, so no `TRUSTED_PROXIES`
  override is needed when nginx is on the same host. Add the LB's IP there
  if nginx itself sits behind another proxy.

## Operations

### Health check

```bash
curl http://127.0.0.1:8080/health
# -> ok
```

### Reloading the whitelist

Either edit the file (picked up within 5 s) or send `SIGHUP`:

```bash
systemctl reload companion-relay   # if your unit maps reload to SIGHUP
# or
kill -HUP $(pidof node)
```

### Forgetting all pinned identities

Stop the relay, delete `pinned_identities.json`, restart. All `sid`s will be
re-pinned on next connect. Use this only when you've intentionally re-paired
every device — otherwise a stolen `sid` would be re-pinned to the attacker.

### Decoding hashed log lines

If you need to map `~a1b2c3d4e5` back to a real JID or IP, restart with
`LOG_DEBUG=1` temporarily. The hashes are not deterministic across restarts.

## Tests

```bash
node test/run.js
```

End-to-end test harness — spawns the server on a temp port and drives the
happy-path, whitelist, pinning, signature, size-cap, and grace-window paths.
21 cases at time of writing.
