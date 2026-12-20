#!/usr/bin/env bash
set -euo pipefail

base_url=${1:?Usage: smoke.sh http://verified-internal-host:8002}
base_url=${base_url%/}
profile=${VALHALLA_COSTING:-motor_scooter}
# Fixed synthetic test points within the initial pilot extract.
first_lat=26.7019
first_lon=84.1810
second_lat=26.7267
second_lon=84.1551

route() {
    curl --fail --silent --show-error --max-time 10 \
        -H 'Content-Type: application/json' \
        --data "{\"locations\":[{\"lat\":$1,\"lon\":$2},{\"lat\":$3,\"lon\":$4}],\"costing\":\"$profile\",\"units\":\"kilometers\"}" \
        "$base_url/route" | jq -e '
            .trip.summary | select(.time > 0 and .length > 0) | {seconds: .time, kilometres: .length}
        '
}

route "$first_lat" "$first_lon" "$second_lat" "$second_lon"
route "$second_lat" "$second_lon" "$first_lat" "$first_lon"
curl --fail --silent --show-error --max-time 20 \
    -H 'Content-Type: application/json' \
    --data "{\"locations\":[{\"lat\":$first_lat,\"lon\":$first_lon}],\"costing\":\"$profile\",\"polygons\":true,\"denoise\":0,\"contours\":[{\"time\":10},{\"time\":20},{\"time\":30}]}" \
    "$base_url/isochrone" | jq -e '
        [.features[] | select(.geometry.type == "Polygon" or .geometry.type == "MultiPolygon") | .properties.contour]
        | sort | select(. == [10, 20, 30])
    '
