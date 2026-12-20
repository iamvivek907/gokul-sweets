# syntax=docker/dockerfile:1
ARG VALHALLA_IMAGE=ghcr.io/valhalla/valhalla:3.6.3@sha256:2b19ea46551a9687b245022551183829d817fdee9b58c5e7b2adb6e422749c43

FROM ${VALHALLA_IMAGE} AS graph
RUN apt-get update && apt-get install -y --no-install-recommends osmium-tool \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /work
# Clip one snapshot so routes across the Uttar Pradesh/Bihar border share a graph.
ARG MAP_BOUNDS=83.45,26.20,84.75,27.22
ARG MAP_SOURCE=https://download.geofabrik.de/asia/india-latest.osm.pbf
RUN curl --fail --silent --show-error --location --retry 3 --max-time 1200 \
      "$MAP_SOURCE" --output /work/india.osm.pbf && \
    osmium extract --strategy complete_ways --bbox "$MAP_BOUNDS" \
      --output /work/pilot.osm.pbf /work/india.osm.pbf && \
    rm /work/india.osm.pbf

RUN mkdir -p /opt/gokul-valhalla/tiles && \
    valhalla_build_config \
      --mjolnir-tile-dir /opt/gokul-valhalla/tiles \
      --mjolnir-tile-extract "" \
      --mjolnir-admin "" \
      --mjolnir-max-cache-size 67108864 \
      --mjolnir-concurrency 2 \
      > /opt/gokul-valhalla/valhalla.json && \
    valhalla_build_tiles -c /opt/gokul-valhalla/valhalla.json /work/pilot.osm.pbf && \
    test -n "$(find /opt/gokul-valhalla/tiles -name '*.gph' -print -quit)" && \
    sha256sum /work/pilot.osm.pbf | cut -d ' ' -f 1 > /opt/gokul-valhalla/dataset.sha256

FROM ${VALHALLA_IMAGE}
COPY --from=graph /opt/gokul-valhalla /opt/gokul-valhalla
WORKDIR /opt/gokul-valhalla
USER 10001:10001
EXPOSE 8002
ENTRYPOINT ["/bin/sh", "-ec", "printf 'Gokul DEV Valhalla dataset sha256=%s\\n' \"$(cat dataset.sha256)\"; exec valhalla_service valhalla.json 1"]
