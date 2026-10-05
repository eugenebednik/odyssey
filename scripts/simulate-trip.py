#!/usr/bin/env python3
"""
Fills a group trip with fake members walking around a city, so the map can be watched with
more than one pin on it.

Each member joins through the public API exactly as a person would — a session, a join, then a
position every few seconds — so this exercises the real path, not a fixture.

    ./simulate-trip.py <TRIP_CODE> [--minutes 5] [--members 12]

Positions are overwritten server-side, as they are for a real member: this creates no history,
and everything disappears when the trip ends or expires.
"""
import argparse
import json
import math
import random
import sys
import threading
import time
import urllib.error
import urllib.request

API = "https://odyssey-planner-api.fly.dev"

# Montréal, around the area the app opens on.
CENTRE = (45.5019, -73.5674)

NAMES = [
    "Roman", "Ana", "Mateo", "Priya", "Jonas", "Lea",
    "Tomás", "Yuki", "Sofia", "Omar", "Elise", "Niall",
    "Marta", "Kwame", "Ingrid",
]


def post(path, body, token=None, pass_token=None, method="POST", timeout=10):
    data = json.dumps(body).encode() if body is not None else None
    request = urllib.request.Request(f"{API}{path}", data=data, method=method)
    request.add_header("Content-Type", "application/json")
    if token:
        request.add_header("Authorization", f"Bearer {token}")
    if pass_token:
        request.add_header("X-Trip-Token", pass_token)
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            return json.loads(response.read() or "{}")
    except urllib.error.HTTPError as err:
        detail = err.read().decode()[:160]
        raise SystemExit(f"{method} {path} → {err.code}: {detail}")


class Walker:
    """One fake member, drifting outward and wandering."""

    def __init__(self, name, code):
        self.name = name
        self.code = code
        self.session = post("/v1/session", {"client": "web"})["token"]
        joined = post(f"/v1/trips/{code}/join", {"displayName": name}, token=self.session)
        self.pass_token = joined["tripToken"]

        # Spread them around the centre: a bearing each, and a different distance out, so the
        # map shows a group scattered across a city rather than a cluster on one street.
        self.sent = 0
        self.failures = 0
        self.last_error = None
        bearing = random.uniform(0, 2 * math.pi)
        distance_km = random.uniform(0.4, 3.5)
        self.lat = CENTRE[0] + (distance_km / 111.0) * math.cos(bearing)
        self.lng = CENTRE[1] + (distance_km / (111.0 * math.cos(math.radians(CENTRE[0])))) * math.sin(bearing)
        self.heading = random.uniform(0, 2 * math.pi)

    def step(self, seconds, speed=1.4):
        # 1.4 m/s is walking; a higher speed makes the movement visible between two glances.
        self.heading += random.uniform(-0.4, 0.4)
        metres = speed * seconds
        self.lat += (metres / 111_000.0) * math.cos(self.heading)
        self.lng += (metres / (111_000.0 * math.cos(math.radians(self.lat)))) * math.sin(self.heading)

    def send(self):
        # A ping that fails is a dropped ping — the same thing a phone in a tunnel does — and
        # must never hold up the rest of the group.
        try:
            self._send()
            self.sent += 1
        except Exception as err:
            self.failures += 1
            self.last_error = f"{type(err).__name__}: {err}"

    def _send(self):
        post(
            f"/v1/trips/{self.code}/me/position",
            {"lat": round(self.lat, 6), "lng": round(self.lng, 6), "accuracyM": random.randint(5, 25)},
            token=self.session,
            pass_token=self.pass_token,
            method="PUT",
        )

    def leave(self):
        post(f"/v1/trips/{self.code}/me", None, token=self.session, pass_token=self.pass_token, method="DELETE")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("code")
    parser.add_argument("--members", type=int, default=12)
    parser.add_argument("--minutes", type=float, default=5)
    parser.add_argument("--interval", type=float, default=5)
    parser.add_argument("--speed", type=float, default=1.4,
                        help="metres per second: 1.4 walks, 12 drives")
    parser.add_argument("--leave-when-done", action="store_true",
                        help="remove the fake members at the end rather than leaving them in the trip")
    args = parser.parse_args()

    names = random.sample(NAMES, min(args.members, len(NAMES)))
    print(f"Joining {len(names)} members to {args.code}…", flush=True)

    walkers = []
    for name in names:
        walkers.append(Walker(name, args.code))
        print(f"  {name} joined", flush=True)

    print(f"Walking for {args.minutes} minutes, a position every {args.interval}s each. "
          f"Ctrl-C to stop.", flush=True)

    # Each walker keeps its own clock, started at a random offset. Real phones are not
    # synchronised, and sending all twelve at the same instant tests a burst nobody will ever
    # send while making the trip look slower than it is.
    deadline = time.time() + args.minutes * 60
    stop = threading.Event()

    def live(walker):
        stop.wait(random.uniform(0, args.interval))
        while not stop.is_set() and time.time() < deadline:
            walker.send()
            walker.step(args.interval, args.speed)
            stop.wait(args.interval)

    threads = [threading.Thread(target=live, args=(w,), daemon=True) for w in walkers]
    for t in threads:
        t.start()

    try:
        while time.time() < deadline and any(t.is_alive() for t in threads):
            time.sleep(10)
            sent = sum(w.sent for w in walkers)
            dropped = sum(w.failures for w in walkers)
            print(f"  {sent} positions sent, {dropped} dropped", flush=True)
    except KeyboardInterrupt:
        print("\nstopping", flush=True)

    stop.set()
    for t in threads:
        t.join(timeout=15)

    if args.leave_when_done:
        for w in walkers:
            try:
                w.leave()
            except SystemExit:
                pass
        print("fake members removed from the trip", flush=True)
    else:
        print("fake members left in place; they age off the map a few minutes after this stops",
              flush=True)


if __name__ == "__main__":
    main()
