# Deploying Tomato Live with Cloudflare Tunnel

Tomato Live runs a **Java 21 Spring Boot** modular monolith with **always-on RabbitMQ consumers**, **500ms transactional outbox relay**, **SSE live tracking**, **MySQL 8.4 (InnoDB)**, **Redis 7.4**, and **RabbitMQ 4**.

Using **Cloudflare Tunnel (`cloudflared`)** with Docker Compose gives you:
- **100% Free** public HTTPS endpoint with Cloudflare TLS + DDoS protection (no open inbound firewall ports required).
- **Non-sleeping backend & consumers** (when hosted on an always-on Linux VM/VPS such as Oracle Cloud Always-Free, DigitalOcean, Hetzner, AWS EC2, etc.).
- **Zero-buffering SSE support** (`Cache-Control: no-cache, no-transform` + `X-Accel-Buffering: no`) and **real client IP rate limiting** (`CF-Connecting-IP` + `server.forward-headers-strategy: framework`).

---

## Option 1 (Recommended for Production): Cloudflare Named Tunnel (Permanent Custom Domain)

### 1. Create the Tunnel in Cloudflare Dashboard
1. Open [Cloudflare Dashboard -> Networking -> Tunnels](https://dash.cloudflare.com/?to=/:account/tunnels) (requires a domain added to Cloudflare DNS).
2. Click **Create a tunnel** -> choose **Cloudflared** -> name it `tomato-live` -> click **Save tunnel**.
3. Copy the **Tunnel Token** (keep it private — never commit it to Git).
4. Under **Published application routes**, add a public hostname:
   - **Subdomain:** `api` (or your chosen hostname, e.g. `api.yourdomain.com`)
   - **Service Type:** `HTTP`
   - **URL:** `app:8080` *(Docker internal service name from `compose.yaml`)*

### 2. Configure `.env` on Your Always-On Host
```bash
cp .env.example .env
```
Fill in strong private secrets in `.env`:
- `MYSQL_ROOT_PASSWORD`, `MYSQL_PASSWORD`, `DB_PASSWORD`
- `RABBITMQ_USERNAME`, `RABBITMQ_PASSWORD`
- `JWT_SECRET` (32+ random characters)
- `ADMIN_EMAIL`, `ADMIN_PASSWORD`
- `PAYMENT_WEBHOOK_SECRET` (set the evaluation secret only in deployment `.env`, never Git)
- `EVAL_HOOKS_ENABLED=true` (when required for automated evaluation)
- `FRONTEND_ORIGIN=https://yourdomain.com`
- `CLOUDFLARE_TUNNEL_TOKEN=<your_tunnel_token>`

### 3. Start the Full Non-Sleeping Stack
```bash
docker compose --profile tunnel up -d --build
docker compose ps
```

### 4. Verify Public Endpoints
```bash
curl -fsS https://api.yourdomain.com/actuator/health
curl -I https://api.yourdomain.com/docs
```
Verify `/actuator/health` reports `UP` for `db`, `redis`, and `rabbit`, and `/docs` renders Swagger UI over HTTPS.

---

## Option 2 (Zero-Domain Instant HTTPS Demo): Cloudflare Quick Tunnel

If you do not have a custom domain yet and want to verify live HTTPS routing immediately (note: Quick Tunnel URLs are ephemeral and intended for temporary testing, not long-term production):

```bash
docker compose --profile quick-tunnel up -d --build
docker logs tomato-cloudflared-quick 2>&1 | grep trycloudflare.com
```

Open the printed `https://<random>.trycloudflare.com/actuator/health` and `https://<random>.trycloudflare.com/docs`.

> **Important Assignment Rule:** For final grading, run Docker Compose on a **non-sleeping always-on host/VPS** (not a laptop that sleeps) and use a permanent **Named Tunnel** URL so RabbitMQ consumers, outbox relay, and safety sweepers stay continuously active.
