#!/usr/bin/env python3
"""
Tomato Live — End-to-End Load & Dispatch Simulator (M10 Step 41)

Uses Python 3 standard library only (zero external dependencies):
1. Loads or seeds actors via POST /api/eval/actors (default: 100 riders, 10 restaurants, 40 customers).
2. Moves riders and sends location pings every 5 seconds to POST /api/riders/{id}/location.
3. Creates 200 orders (with Idempotency-Key), sends HMAC-SHA256 signed payment webhooks
   to POST /api/payments/webhook, accepts and marks READY via POST /api/orders/{id}/status.
4. Riders poll GET /api/riders/{id}/offers, accept most offers, and intentionally ignore
   a configurable subset (~5%) to exercise real 30-second RabbitMQ expiry & requeue.
5. Completes PICKED_UP -> DELIVERED and prints a reproducible report with delivered orders,
   assignment latency (min/avg/p50/p95/max), expired offers, HTTP failures, and capacity violations.
"""

import argparse
import concurrent.futures
import hashlib
import hmac
import json
import math
import os
import sys
import threading
import time
import urllib.error
import urllib.request
import uuid


def http_json(method: str, url: str, payload=None, headers=None, timeout: float = 15.0):
    req_headers = {"Accept": "application/json"}
    if headers:
        req_headers.update(headers)
    data = None
    if payload is not None:
        if isinstance(payload, (bytes, bytearray)):
            data = payload
        else:
            data = json.dumps(payload, separators=(",", ":")).encode("utf-8")
        req_headers.setdefault("Content-Type", "application/json")
    req = urllib.request.Request(url, data=data, headers=req_headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8")
            return resp.status, (json.loads(raw) if raw else None)
    except urllib.error.HTTPError as err:
        raw = err.read().decode("utf-8", errors="replace")
        try:
            body = json.loads(raw) if raw else None
        except Exception:
            body = raw
        return err.code, body
    except Exception as exc:
        return 0, str(exc)


def sign_webhook(secret: str, timestamp_sec: int, raw_body: bytes) -> str:
    mac = hmac.new(secret.encode("utf-8"), digestmod=hashlib.sha256)
    mac.update(f"{timestamp_sec}.".encode("utf-8"))
    mac.update(raw_body)
    return f"t={timestamp_sec},v1={mac.hexdigest()}"


def percentile(sorted_values, p: float) -> float:
    if not sorted_values:
        return 0.0
    idx = min(len(sorted_values) - 1, max(0, math.ceil(p * len(sorted_values)) - 1))
    return float(sorted_values[idx])


def main() -> int:
    parser = argparse.ArgumentParser(description="Tomato Live end-to-end load & dispatch simulator")
    parser.add_argument("--base-url", default=os.environ.get("BASE_URL", "http://localhost:8080"))
    parser.add_argument("--actors-file", default=os.environ.get("ACTORS_FILE", ""))
    parser.add_argument("--riders", type=int, default=int(os.environ.get("RIDERS", "100")))
    parser.add_argument("--restaurants", type=int, default=int(os.environ.get("RESTAURANTS", "10")))
    parser.add_argument("--customers", type=int, default=int(os.environ.get("CUSTOMERS", "40")))
    parser.add_argument("--rider-capacity", type=int, default=int(os.environ.get("RIDER_CAPACITY", "2")))
    parser.add_argument("--orders", type=int, default=int(os.environ.get("ORDERS", "200")))
    parser.add_argument("--ignore-offers", type=int, default=int(os.environ.get("IGNORE_OFFERS", "10")))
    parser.add_argument("--ping-interval", type=float, default=float(os.environ.get("PING_INTERVAL_SEC", "5.0")))
    parser.add_argument("--timeout", type=float, default=float(os.environ.get("SIMULATOR_TIMEOUT_SEC", "180.0")))
    args = parser.parse_args()

    webhook_secret = os.environ.get("PAYMENT_WEBHOOK_SECRET", "").strip()
    if not webhook_secret:
        print("ERROR: PAYMENT_WEBHOOK_SECRET environment variable must be set.", file=sys.stderr)
        return 2

    base_url = args.base_url.rstrip("/")
    base_lat, base_lng = 28.6139, 77.2090

    # 1. Load seeded actors or create via /api/eval/actors
    if args.actors_file and os.path.exists(args.actors_file):
        with open(args.actors_file, "r", encoding="utf-8") as fh:
            actors = json.load(fh)
    else:
        status, actors = http_json(
            "POST",
            f"{base_url}/api/eval/actors",
            payload={
                "riders": args.riders,
                "restaurants": args.restaurants,
                "customers": args.customers,
                "near": {"lat": base_lat, "lng": base_lng},
                "rider_capacity": args.rider_capacity,
            },
        )
        if status != 200 or not isinstance(actors, dict):
            print(f"ERROR: Failed to seed actors via /api/eval/actors (HTTP {status}): {actors}", file=sys.stderr)
            return 1

    riders = actors["riders"]
    restaurants = actors["restaurants"]
    customers = actors["customers"]
    print(
        f"[simulator] Loaded {len(riders)} riders, {len(restaurants)} restaurants, "
        f"{len(customers)} customers (target orders={args.orders}, ignore_offers={args.ignore_offers})"
    )

    start_ts = time.monotonic()
    stop_event = threading.Event()
    lock = threading.Lock()

    http_errors = 0
    capacity_violations = 0
    ignored_offer_ids = set()
    ready_at_by_order = {}
    assignment_latencies_ms = []
    delivered_order_ids = set()
    all_order_ids = []
    order_customer_token = {}

    def record_error():
        nonlocal http_errors
        with lock:
            http_errors += 1

    def ping_rider(idx: int, rider: dict, tick: int):
        lat = base_lat + ((idx % 10) - 5) * 0.001 + (tick % 6) * 0.0002
        lng = base_lng + ((idx // 10) - 5) * 0.001 + (tick % 6) * 0.0002
        code, _ = http_json(
            "POST",
            f"{base_url}/api/riders/{rider['id']}/location",
            payload={"lat": round(lat, 6), "lng": round(lng, 6)},
            headers={"Authorization": f"Bearer {rider['token']}"},
        )
        if code != 200:
            record_error()

    # Initial GPS ping for all riders so Redis GEO + last_seen are populated before dispatch
    with concurrent.futures.ThreadPoolExecutor(max_workers=20) as pool:
        futs = [pool.submit(ping_rider, i, r, 0) for i, r in enumerate(riders)]
        concurrent.futures.wait(futs)

    # Background thread: move riders and ping every 5 seconds
    def rider_gps_loop():
        tick = 1
        while not stop_event.wait(args.ping_interval):
            with concurrent.futures.ThreadPoolExecutor(max_workers=20) as pool:
                futs = [pool.submit(ping_rider, i, r, tick) for i, r in enumerate(riders)]
                concurrent.futures.wait(futs)
            tick += 1

    gps_thread = threading.Thread(target=rider_gps_loop, daemon=True)
    gps_thread.start()

    # Rider worker threads: poll offers, ignore first N offers to exercise expiry, accept and deliver the rest
    def rider_worker(assigned_riders):
        nonlocal capacity_violations
        while not stop_event.is_set():
            for rider in assigned_riders:
                if stop_event.is_set():
                    break
                rid = rider["id"]
                tok = rider["token"]
                code, offers = http_json(
                    "GET",
                    f"{base_url}/api/riders/{rid}/offers",
                    headers={"Authorization": f"Bearer {tok}"},
                )
                if code != 200 or not isinstance(offers, list):
                    record_error()
                    continue

                for offer in offers:
                    offer_id = offer["id"]
                    order_id = offer["order_id"]

                    with lock:
                        if offer_id in ignored_offer_ids:
                            continue
                        if len(ignored_offer_ids) < args.ignore_offers:
                            ignored_offer_ids.add(offer_id)
                            continue

                    acc_code, _ = http_json(
                        "POST",
                        f"{base_url}/api/riders/{rid}/offers/{offer_id}/accept",
                        payload={},
                        headers={"Authorization": f"Bearer {tok}"},
                    )
                    if acc_code == 200:
                        now_ms = time.monotonic() * 1000.0
                        with lock:
                            r_ts = ready_at_by_order.get(order_id)
                            if r_ts is not None:
                                assignment_latencies_ms.append(max(0.0, now_ms - r_ts))

                        # Check rider profile invariant (active + reserved <= capacity)
                        p_code, profile = http_json(
                            "GET",
                            f"{base_url}/api/riders/{rid}",
                            headers={"Authorization": f"Bearer {tok}"},
                        )
                        if p_code == 200 and isinstance(profile, dict):
                            active = profile.get("active_count", 0)
                            reserved = profile.get("reserved_count", 0)
                            cap = profile.get("capacity", args.rider_capacity)
                            if active < 0 or reserved < 0 or (active + reserved) > cap:
                                with lock:
                                    capacity_violations += 1

                        p1, _ = http_json(
                            "POST",
                            f"{base_url}/api/orders/{order_id}/status",
                            payload={"status": "PICKED_UP"},
                            headers={"Authorization": f"Bearer {tok}"},
                        )
                        if p1 == 200:
                            p2, _ = http_json(
                                "POST",
                                f"{base_url}/api/orders/{order_id}/status",
                                payload={"status": "DELIVERED"},
                                headers={"Authorization": f"Bearer {tok}"},
                            )
                            if p2 == 200:
                                with lock:
                                    delivered_order_ids.add(order_id)
                            else:
                                record_error()
                        else:
                            record_error()
                    elif acc_code != 409:
                        record_error()
            time.sleep(0.2)

    worker_count = min(20, max(1, len(riders)))
    chunk = max(1, math.ceil(len(riders) / worker_count))
    rider_pool = concurrent.futures.ThreadPoolExecutor(max_workers=worker_count)
    rider_futs = [
        rider_pool.submit(rider_worker, riders[i : i + chunk])
        for i in range(0, len(riders), chunk)
    ]

    # Submit orders, sign & send payment webhooks, accept and mark READY
    def submit_order(idx: int):
        customer = customers[idx % len(customers)]
        restaurant = restaurants[idx % len(restaurants)]
        idem_key = f"sim-{uuid.uuid4()}"

        c_code, created = http_json(
            "POST",
            f"{base_url}/api/orders",
            payload={
                "restaurant_id": int(restaurant["id"]),
                "drop": {"lat": 28.6220, "lng": 77.2120},
                "items": [{"name": "Simulator Meal", "qty": 1, "price": 250}],
            },
            headers={
                "Authorization": f"Bearer {customer['token']}",
                "Idempotency-Key": idem_key,
            },
        )
        if c_code != 201 or not isinstance(created, dict):
            record_error()
            return

        order_id = created["id"]
        with lock:
            all_order_ids.append(order_id)
            order_customer_token[order_id] = customer["token"]

        event_payload = {
            "id": f"evt_sim_{order_id}_{uuid.uuid4().hex[:10]}",
            "type": "payment.succeeded",
            "data": {"order_id": order_id, "amount": 250},
        }
        raw_bytes = json.dumps(event_payload, separators=(",", ":")).encode("utf-8")
        sig = sign_webhook(webhook_secret, int(time.time()), raw_bytes)
        w_code, _ = http_json(
            "POST",
            f"{base_url}/api/payments/webhook",
            payload=raw_bytes,
            headers={"X-Signature": sig},
        )
        if w_code != 200:
            record_error()
            return

        a_code, _ = http_json(
            "POST",
            f"{base_url}/api/orders/{order_id}/status",
            payload={"status": "ACCEPTED"},
            headers={"Authorization": f"Bearer {restaurant['token']}"},
        )
        if a_code != 200:
            record_error()
            return

        r_code, _ = http_json(
            "POST",
            f"{base_url}/api/orders/{order_id}/status",
            payload={"status": "READY"},
            headers={"Authorization": f"Bearer {restaurant['token']}"},
        )
        if r_code != 200:
            record_error()
            return

        with lock:
            ready_at_by_order[order_id] = time.monotonic() * 1000.0

    with concurrent.futures.ThreadPoolExecutor(max_workers=20) as order_pool:
        order_futs = [order_pool.submit(submit_order, i) for i in range(args.orders)]
        concurrent.futures.wait(order_futs)

    # Wait for all orders to be delivered or timeout
    deadline = start_ts + args.timeout
    while time.monotonic() < deadline:
        with lock:
            done_count = len(delivered_order_ids)
        if done_count >= args.orders:
            break
        time.sleep(0.5)

    elapsed_sec = time.monotonic() - start_ts
    stop_event.set()
    concurrent.futures.wait(rider_futs, timeout=10)
    rider_pool.shutdown(wait=False)

    # Audit order timelines for expired offers and double assignments
    expired_offers = 0
    double_assignments = 0

    def audit_order(order_id: int):
        nonlocal expired_offers, double_assignments
        tok = order_customer_token[order_id]
        code, detail = http_json(
            "GET",
            f"{base_url}/api/orders/{order_id}",
            headers={"Authorization": f"Bearer {tok}"},
        )
        if code == 200 and isinstance(detail, dict):
            events = detail.get("events", [])
            exp = sum(1 for e in events if e.get("type") == "OFFER_EXPIRED")
            acc = sum(1 for e in events if e.get("type") == "OFFER_ACCEPTED")
            with lock:
                expired_offers += exp
                if acc > 1:
                    double_assignments += 1

    with concurrent.futures.ThreadPoolExecutor(max_workers=20) as audit_pool:
        audit_futs = [audit_pool.submit(audit_order, oid) for oid in all_order_ids]
        concurrent.futures.wait(audit_futs)

    # Final rider capacity audit
    for rider in riders:
        p_code, profile = http_json(
            "GET",
            f"{base_url}/api/riders/{rider['id']}",
            headers={"Authorization": f"Bearer {rider['token']}"},
        )
        if p_code == 200 and isinstance(profile, dict):
            active = profile.get("active_count", 0)
            reserved = profile.get("reserved_count", 0)
            cap = profile.get("capacity", args.rider_capacity)
            if active < 0 or reserved < 0 or (active + reserved) > cap:
                capacity_violations += 1

    sorted_lat = sorted(assignment_latencies_ms)
    avg_lat = (sum(sorted_lat) / len(sorted_lat)) if sorted_lat else 0.0

    report = {
        "total_actors": len(riders) + len(restaurants) + len(customers),
        "riders": len(riders),
        "restaurants": len(restaurants),
        "customers": len(customers),
        "orders_requested": args.orders,
        "delivered_orders": len(delivered_order_ids),
        "elapsed_seconds": round(elapsed_sec, 2),
        "assignment_latency_ms": {
            "min": round(sorted_lat[0], 1) if sorted_lat else 0.0,
            "avg": round(avg_lat, 1),
            "p50": round(percentile(sorted_lat, 0.50), 1),
            "p95": round(percentile(sorted_lat, 0.95), 1),
            "max": round(sorted_lat[-1], 1) if sorted_lat else 0.0,
        },
        "ignored_offers_for_expiry": len(ignored_offer_ids),
        "expired_offers": expired_offers,
        "http_errors": http_errors,
        "double_assignments": double_assignments,
        "capacity_violations": capacity_violations,
    }

    print("\n================ TOMATO LIVE SIMULATOR REPORT ================")
    print(json.dumps(report, indent=2))
    print("==============================================================\n")

    if double_assignments > 0 or capacity_violations > 0 or len(delivered_order_ids) < args.orders:
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
