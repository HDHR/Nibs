# Nibs Telegram VPS Server (Rust + Docker)

Lightweight self-hosted server that receives opt-in transaction events from the Nibs Android app (`POST /api/v1/transactions`), stores them in SQLite, and runs a private Telegram bot via **long-polling** (no public webhook URL needed for Telegram).

## 1. Create your private Telegram bot

1. Open Telegram, message **@BotFather**, run `/newbot`, and copy the `TELEGRAM_BOT_TOKEN`.
2. Send any message (e.g. `hi`) to your new bot.
3. Find your numeric chat ID by opening:
   `https://api.telegram.org/bot<YOUR_BOT_TOKEN>/getUpdates`
   and reading `result[0].message.chat.id` (save it as `ALLOWED_CHAT_ID`).

## 2. Configure & start on your VPS

```bash
cd server
cp .env.example .env
# Generate a strong shared secret for Nibs Android:
openssl rand -hex 32
# Edit .env with TELEGRAM_BOT_TOKEN, ALLOWED_CHAT_ID, and INGEST_TOKEN
chmod 600 .env
docker compose pull
docker compose up -d
```

Check health:

```bash
docker compose ps
docker compose logs -f nibs-server
curl http://127.0.0.1:8080/healthz
```

*(If you change `BIND_ADDR` in `.env` to a custom port such as `0.0.0.0:2980`, update `ports:` in `compose.yaml` to match, e.g. `"127.0.0.1:2980:2980"`, and point your reverse proxy to that port.)*

## 3. Put HTTPS in front of `127.0.0.1:8080`

Nibs Android enforces `https://` (`usesCleartextTraffic="false"`). Example **Caddyfile**:

```caddyfile
nibs.yourdomain.com {
    reverse_proxy 127.0.0.1:8080
}
```

(nginx, Traefik, or Cloudflare Tunnel also work identically—just forward to `http://127.0.0.1:8080`.)

## 4. Connect Nibs Android (`v0.2.0+`)

1. Open **Nibs → Settings → Telegram bridge**.
2. Switch the **Telegram bridge** toggle on.
3. Enter your HTTPS **Server URL** (e.g. `https://nibs.yourdomain.com`) and the exact `INGEST_TOKEN` from `.env`.
4. Tap **Save**, then **Test** — you should receive `"Nibs bridge connected successfully."` on Telegram.

> **Security note:** Never put `TELEGRAM_BOT_TOKEN` on your Android phone. Keep `.env` chmod `600` on your VPS and never commit it to Git.

## Bot Commands (locked to `ALLOWED_CHAT_ID`)

Commands are auto-registered in Telegram's `/` menu on server startup:

- Tap **Include / Selected** directly on any incoming transaction alert.
- `/recent [N]` — show latest `N` transactions (1–25, default 10) with inline toggle buttons and a running **Total** button.
- `/total` or `/sum` — send a copy-ready `<pre>` breakdown and total with native **📋 Copy total** and **📄 Copy list** buttons (Copy list appears whenever the breakdown fits within Telegram's 256-character button limit).
- `/clear` — clear the current selection.
- `/help` — show command summary.

## Backups & Updates

Database file lives in the `nibs_data` Docker volume (`/data/nibs.db`). To update:

```bash
git pull
docker compose pull
docker compose up -d
```
