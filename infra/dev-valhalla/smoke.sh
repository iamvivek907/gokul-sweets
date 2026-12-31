#!/usr/bin/env bash
set -euo pipefail

base_url=${1:?Usage: smoke.sh http://verified-internal-host:8002}
python3 - "${base_url%/}" "${VALHALLA_COSTING:-motor_scooter}" <<'PYTHON'
import json
import math
import sys
import time
import urllib.request

base, profile = sys.argv[1:]
first = (26.7019, 84.1810)
second = (26.7267, 84.1551)


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


opener = urllib.request.build_opener(NoRedirect())


def request(path, payload, deadline):
    remaining = deadline - time.monotonic()
    if remaining <= 0:
        raise TimeoutError("Routing deadline exceeded")
    req = urllib.request.Request(base + path, json.dumps(payload).encode(),
                                 {"Content-Type": "application/json"})
    with opener.open(req, timeout=remaining) as response:
        body = response.read(2_000_001)
        if response.status != 200 or len(body) > 2_000_000 or time.monotonic() > deadline:
            raise ValueError("Invalid or late routing response")
        return json.loads(body)


def location(point, radius=100):
    return dict(lat=point[0], lon=point[1], radius=radius, search_cutoff=radius)


def distance(a, b):
    phi, delta = map(math.radians, (b[0] - a[0], b[1] - a[1]))
    h = math.sin(phi / 2)**2 + math.cos(math.radians(a[0])) * math.cos(math.radians(b[0])) * math.sin(delta / 2)**2
    return 12742000 * math.asin(math.sqrt(max(0, min(1, h))))


def endpoints(shape):
    points, coords, i = [], [0, 0], 0
    while i < len(shape):
        for axis in range(2):
            value, shift = 0, 0
            while True:
                if i >= len(shape) or shift > 30:
                    raise ValueError("Incomplete polyline6")
                chunk = ord(shape[i]) - 63
                i += 1
                if not 0 <= chunk <= 63:
                    raise ValueError("Invalid polyline6")
                value |= (chunk & 31) << shift
                shift += 5
                if chunk < 32:
                    break
            coords[axis] += ~(value >> 1) if value & 1 else value >> 1
        if abs(coords[0]) > 90000000 or abs(coords[1]) > 180000000:
            raise ValueError("Invalid coordinate")
        points.append(tuple(c / 1000000 for c in coords))
    return points[0], points[-1]


def measured(a, b, costing, radius, deadline):
    trip = request("/route", dict(locations=[location(a, radius), location(b, radius)],
                                  costing=costing, units="kilometers"), deadline)["trip"]
    seconds, metres = trip["summary"]["time"], trip["summary"]["length"] * 1000
    if not all(math.isfinite(v) and v >= 0 for v in (seconds, metres)) or len(trip["legs"]) != 1:
        raise ValueError("Invalid measured route")
    start, end = endpoints(trip["legs"][0]["shape"])
    displacement = distance(start, end)
    if metres + 2 < displacement or (seconds == 0 and (metres > 2 or displacement > 2)):
        raise ValueError("Inconsistent route measurements")
    return seconds, metres, start, end


def access(a, b, deadline):
    gap = distance(a, b)
    if gap > 100:
        raise ValueError("Vehicle endpoint too far from pin")
    if gap <= 10:
        return math.ceil(gap), gap
    seconds, metres, start, end = measured(a, b, "pedestrian", 10, deadline)
    start_gap, end_gap = distance(a, start), distance(b, end)
    seconds += math.ceil(start_gap + end_gap)
    metres += start_gap + end_gap
    if max(start_gap, end_gap) > 10 or not 0 < seconds <= 300 or not gap - 2 <= metres <= 300:
        raise ValueError("No verified pedestrian access")
    return seconds, metres


for a, b in ((first, second), (second, first)):
    deadline = time.monotonic() + 4
    seconds, metres, start, end = measured(a, b, profile, 100, deadline)
    for x, y in ((a, start), (end, b)):
        extra_seconds, extra_metres = access(x, y, deadline)
        seconds += extra_seconds
        metres += extra_metres
    if seconds <= 0 or metres <= 0:
        raise ValueError("Empty test route")
    print(json.dumps(dict(seconds=seconds, kilometres=metres / 1000)))

features = request("/isochrone", dict(locations=[location(first)], costing=profile,
    polygons=True, denoise=0, generalize=10, contours=[dict(time=t) for t in (10, 20, 30)]),
    time.monotonic() + 4)["features"]
contours = sorted(f["properties"]["contour"] for f in features
                  if f["geometry"]["type"] in ("Polygon", "MultiPolygon")
                  and f["properties"]["contour"] in (10, 20, 30))
if contours != [10, 20, 30]:
    raise ValueError("Incomplete or duplicate coverage contours")
print(json.dumps(contours))
PYTHON
