#!/usr/bin/env python3
"""
Tomato Load Simulator (G2 & Evaluation Checklist)
Zero external dependencies (Python 3 stdlib only).

Simulates N moving riders (pinging every 5s, polling & accepting offers) and M orders
over a configurable duration, asserting zero double assignments and zero capacity overflows.

Usage:
    python3 scripts/simulator.py --base-url http://localhost:8080 --riders 100 --orders 300 --duration 120
"""

import argparse
import concurrent.futures
import hashlib
import hmac
import json
import os
import random
import threading
import time
import urllib.error
import urllib.request
import uuid


def http_json(base_url, method, path, body=None, token=None, headers=None, timeout=15):
    url = base_url.rstrip("/") + path
    raw_body = json.dumps(body).encode("utf-8") if body is not None else None
    req_headers = {"Accept": "application/json"}
    if raw_body is not None:
        req_headers["Content-Type"] = "application/json"
    if token:
        req_headers["Authorization"] = f"Bearer {token}"
    if headers:
        req_headers.update(headers)

    req = urllib.request.Request(url, data=raw_body, headers=req_headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            data = resp.read().decode("utf-8")
            return resp.status, (json.loads(data) if data else {})
    except urllib.error.HTTPError as err:
        data = err.read().decode("utf-8")
        try:
            parsed = json.loads(data) if data else {}
        except Exception:
            parsed = {"raw": data}
        return err.code, parsed


def sign_webhook(secret, raw_body_bytes, timestamp=None):
    ts = int(timestamp if timestamp is not None else time.time())
    message = f"{ts}.".encode("utf-8") + raw_body_bytes
    sig = hmac.new(secret.encode("utf-8"), message, hashlib.sha256).hexdigest()
    return f"t={ts},v1={sig}"


def main():
    parser = argparse.ArgumentParser(description="Tomato concurrent load simulator")
    parser.add_argument("--base-url", default="http://localhost:8080")
    parser.add_argument("--riders", type=int, default=100)
    parser.add_argument("--restaurants", type=int, default=10)
    parser.add_argument("--customers", type=int, default=40)
    parser.add_argument("--orders", type=int, default=300)
    parser.add_argument("--capacity", type=int, default=2)
    parser.add_argument("--duration", type=int, default=120, help="Spread order creation over N seconds")
    parser.add_argument(
        "--webhook-secret",
        default=os.environ.get("PAYMENT_WEBHOOK_SECRET"),
        help="Webhook HMAC secret (defaults to PAYMENT_WEBHOOK_SECRET env var)",
    )
    parser.add_argument("--center-lat", type=float, default=28.6139)
    parser.add_argument("--center-lng", type=float, default=77.2090)
    args = parser.parse_args()

    if not args.webhook_secret:
        raise SystemExit(
            "Missing webhook secret: set PAYMENT_WEBHOOK_SECRET in your environment "
            "(e.g. `set -a; source .env; set +a`) or pass --webhook-secret."
        )

    print(f"[1/4] Provisioning {args.riders} riders, {args.restaurants} restaurants, {args.customers} customers...")
    status, actors = http_json(
        args.base_url,
        "POST",
        "/api/eval/actors",
        body={
            "riders": args.riders,
            "restaurants": args.restaurants,
            "customers": args.customers,
            "near": {"lat": args.center_lat, "lng": args.center_lng},
            "rider_capacity": args.capacity,
        },
        timeout=30,
    )
    if status != 200:
        raise SystemExit(f"Failed to provision actors (HTTP {status}): {actors}")

    riders = actors["riders"]
    restaurants = actors["restaurants"]
    customers = actors["customers"]

    lock = threading.Lock()
    stop_event = threading.Event()
    stats = {
        "orders_created": 0,
        "orders_ready": 0,
        "orders_failed": 0,
        "offers_accepted": 0,
        "offer_conflicts": 0,
        "orders_delivered": 0,
        "location_pings": 0,
        "double_assignments": 0,
        "capacity_violations": 0,
    }
    order_assignments = {}  # order_id -> set(rider_id)
    rider_active_count = {r["id"]: 0 for r in riders}
    restaurant_tokens = {r["id"]: r["token"] for r in restaurants}
    order_ready_at = {}
    assign_latencies = []

    def rider_loop(rider):
        rid = rider["id"]
        token = rider["token"]
        lat = args.center_lat + random.uniform(-0.015, 0.015)
        lng = args.center_lng + random.uniform(-0.015, 0.015)
        last_ping = 0.0

        while not stop_event.is_set():
            now = time.time()
            if now - last_ping >= 5.0:
                lat += random.uniform(-0.0008, 0.0008)
                lng += random.uniform(-0.0008, 0.0008)
                code, _ = http_json(
                    args.base_url,
                    "POST",
                    f"/api/riders/{rid}/location",
                    body={"lat": lat, "lng": lng, "speed_kmh": 24.0},
                    token=token,
                )
                if code == 200:
                    with lock:
                        stats["location_pings"] += 1
                last_ping = now

            code, offer_resp = http_json(args.base_url, "GET", f"/api/riders/{rid}/offers", token=token)
            if code == 200:
                for offer in offer_resp.get("offers", []):
                    offer_id = offer["offer_id"]
                    order_id = offer["order_id"]
                    acode, _ = http_json(
                        args.base_url,
                        "POST",
                        f"/api/riders/{rid}/offers/{offer_id}/accept",
                        token=token,
                    )
                    if acode == 200:
                        with lock:
                            stats["offers_accepted"] += 1
                            assigned = order_assignments.setdefault(order_id, set())
                            assigned.add(rid)
                            if len(assigned) > 1:
                                stats["double_assignments"] += 1
                            rider_active_count[rid] += 1
                            if rider_active_count[rid] > args.capacity:
                                stats["capacity_violations"] += 1
                            if order_id in order_ready_at:
                                assign_latencies.append(time.time() - order_ready_at[order_id])

                        # Progress order to PICKED_UP -> DELIVERED quickly to free capacity
                        http_json(
                            args.base_url,
                            "POST",
                            f"/api/orders/{order_id}/status",
                            body={"status": "PICKED_UP"},
                            token=token,
                        )
                        time.sleep(random.uniform(0.3, 1.0))
                        dcode, _ = http_json(
                            args.base_url,
                            "POST",
                            f"/api/orders/{order_id}/status",
                            body={"status": "DELIVERED"},
                            token=token,
                        )
                        if dcode == 200:
                            with lock:
                                stats["orders_delivered"] += 1
                                rider_active_count[rid] = max(0, rider_active_count[rid] - 1)
                    elif acode == 409:
                        with lock:
                            stats["offer_conflicts"] += 1

            time.sleep(0.5)

    def place_and_prepare_order(idx):
        cust = random.choice(customers)
        rest = random.choice(restaurants)
        idem_key = f"sim-{uuid.uuid4()}"

        code, order = http_json(
            args.base_url,
            "POST",
            "/api/orders",
            body={
                "restaurant_id": rest["id"],
                "items": [{"name": "Biryani", "quantity": 1, "unit_price": 250.00}],
                "delivery_lat": args.center_lat + random.uniform(-0.02, 0.02),
                "delivery_lng": args.center_lng + random.uniform(-0.02, 0.02),
            },
            token=cust["token"],
            headers={"Idempotency-Key": idem_key},
        )
        if code != 201:
            with lock:
                stats["orders_failed"] += 1
            return

        order_id = order["id"]
        with lock:
            stats["orders_created"] += 1

        # Signed payment.succeeded webhook
        webhook_payload = {
            "id": f"evt_sim_{uuid.uuid4().hex}",
            "type": "payment.succeeded",
            "data": {"order_id": order_id, "amount": float(order["total"])},
        }
        raw_bytes = json.dumps(webhook_payload).encode("utf-8")
        sig_header = sign_webhook(args.webhook_secret, raw_bytes)
        req = urllib.request.Request(
            args.base_url.rstrip("/") + "/api/payments/webhook",
            data=raw_bytes,
            headers={"Content-Type": "application/json", "X-Signature": sig_header},
            method="POST",
        )
        try:
            with urllib.request.urlopen(req, timeout=15) as resp:
                if resp.status != 200:
                    with lock:
                        stats["orders_failed"] += 1
                    return
        except Exception:
            with lock:
                stats["orders_failed"] += 1
            return

        rtok = restaurant_tokens[rest["id"]]
        c1, _ = http_json(args.base_url, "POST", f"/api/orders/{order_id}/status", {"status": "ACCEPTED"}, rtok)
        c2, _ = http_json(args.base_url, "POST", f"/api/orders/{order_id}/status", {"status": "READY"}, rtok)
        if c1 == 200 and c2 == 200:
            with lock:
                stats["orders_ready"] += 1
                order_ready_at[order_id] = time.time()
        else:
            with lock:
                stats["orders_failed"] += 1

    print("[2/4] Starting moving riders...")
    rider_threads = []
    for r in riders:
        t = threading.Thread(target=rider_loop, args=(r,), daemon=True)
        t.start()
        rider_threads.append(t)

    # Give riders 2s to emit initial location pings into Redis GEO
    time.sleep(2.0)

    print(f"[3/4] Sending {args.orders} orders over {args.duration}s...")
    interval = max(0.01, args.duration / max(1, args.orders))
    with concurrent.futures.ThreadPoolExecutor(max_workers=20) as pool:
        futs = []
        for i in range(args.orders):
            futs.append(pool.submit(place_and_prepare_order, i))
            time.sleep(interval)
        for f in futs:
            f.result()

    print("[4/4] Draining pending dispatch/deliveries for 20s...")
    time.sleep(20.0)
    stop_event.set()
    for t in rider_threads:
        t.join(timeout=2.0)

    assign_latencies.sort()
    p50 = assign_latencies[len(assign_latencies) // 2] if assign_latencies else 0.0
    p95 = assign_latencies[int(len(assign_latencies) * 0.95)] if assign_latencies else 0.0

    print("\n=== Tomato Simulation Report ===")
    for k, v in stats.items():
        print(f"  {k:22s}: {v}")
    print(f"  {'assign_latency_p50':22s}: {p50:.2f}s")
    print(f"  {'assign_latency_p95':22s}: {p95:.2f}s")

    if stats["double_assignments"] > 0 or stats["capacity_violations"] > 0:
        raise SystemExit("INVARIANT VIOLATION DETECTED!")
    print("\nPASS: Zero double assignments and zero capacity violations.")


if __name__ == "__main__":
    main()
