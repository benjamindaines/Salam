# Horizontal scaling

The relay is single-threaded Node. To go past one core: spawn N processes on
N ports and have nginx hash incoming connections to the same worker for both
halves of a pair.

The sid is in the WS URL (`/relay?sid=...`) so nginx can route on it without
parsing the WS handshake.

## systemd template — one unit, N instances

`/etc/systemd/system/companion-relay@.service`:

```ini
[Unit]
Description=Salam companion relay (worker %i)
After=network.target

[Service]
Type=simple
User=companion
WorkingDirectory=/opt/companion-relay
# Each instance binds 8280 + %i: companion-relay@1 → 8281, @2 → 8282, ...
Environment=PORT=828%i
Environment=HOST=127.0.0.1
ExecStart=/usr/bin/node server.js
Restart=on-failure
RestartSec=5

[Install]
WantedBy=multi-user.target
```

Bring up four workers (one per core on a small VPS):

```bash
sudo systemctl daemon-reload
sudo systemctl enable --now companion-relay@1 companion-relay@2 \
                             companion-relay@3 companion-relay@4
```

## nginx upstream — consistent hash on the sid

```nginx
upstream companion_relay {
    hash $arg_sid consistent;
    server 127.0.0.1:8281;
    server 127.0.0.1:8282;
    server 127.0.0.1:8283;
    server 127.0.0.1:8284;
}

server {
    # ... (the existing companion server block from README) ...

    location = /relay {
        proxy_pass http://companion_relay/relay$is_args$args;
        proxy_http_version 1.1;
        proxy_set_header Upgrade           $http_upgrade;
        proxy_set_header Connection        $connection_upgrade;
        proxy_set_header Host              $host;
        proxy_set_header X-Real-IP         $remote_addr;
        proxy_set_header X-Forwarded-For   $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_read_timeout 1d;
        proxy_send_timeout 1h;
        proxy_buffering off;
    }
}
```

Key points:

- `hash $arg_sid consistent` — adding/removing a worker only re-routes ~1/N of
  active sids, the rest stay on their original worker.
- `$is_args$args` on the `proxy_pass` line carries the query string through;
  without it the upstream loses `?sid=...` and the relay's sanity check would
  warn `sid_routing_mismatch`.

## Capacity sketch

A single Node process holds roughly 1–2k concurrent bridges before its event
loop becomes the bottleneck. With four workers on a 4-vCPU VPS that's 5–10k
concurrent pairs — well past where you'd switch to a different architecture
anyway (Cloudflare Workers + Durable Objects, or persistent session storage).

## Single-process deployment

If you're not at the scale where you need this, don't bother. The relay still
runs fine as a single process — the `?sid=` URL parameter is ignored when no
LB is in the picture.
