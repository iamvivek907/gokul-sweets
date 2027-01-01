"use client";

import {useEffect, useRef, useState} from "react";
import type {FeatureCollection} from "geojson";
import type {LayerGroup, Map as LeafletMap, TileEvent, TileErrorEvent} from "leaflet";
import "leaflet/dist/leaflet.css";

export type DeliveryPoint = {latitude: number; longitude: number};

const INDIA: DeliveryPoint = {latitude: 23, longitude: 80};
const tiles = "https://tile.openstreetmap.org/{z}/{x}/{y}.png";

export default function DeliveryMap({center, points, boundary = false, previous, features, onMovePoint, readOnly = false, onPick, onVerificationChange, minimumZoom = 14, mapLabel, instruction, recenterRevision = 0, onUserInteraction}: {
    center?: DeliveryPoint;
    points: DeliveryPoint[];
    boundary?: boolean;
    previous?: DeliveryPoint[];
    features?: FeatureCollection;
    readOnly?: boolean;
    onMovePoint?: (index: number, point: DeliveryPoint) => void;
    onPick: (point: DeliveryPoint) => void;
    onVerificationChange?: (visiblePin: DeliveryPoint | null) => void;
    minimumZoom?: number;
    mapLabel?: string;
    instruction?: string;
    recenterRevision?: number;
    onUserInteraction?: () => void;
}) {
    const element = useRef<HTMLDivElement>(null);
    const picker = useRef(onPick);
    const userInteraction = useRef(onUserInteraction);
    const startingCenter = useRef(center);
    const [initializationAttempt, setInitializationAttempt] = useState(0);
    const [map, setMap] = useState<{map: LeafletMap; overlay: LayerGroup; leaflet: typeof import("leaflet")}>();
    const [unavailable, setUnavailable] = useState(false);
    const [canPick, setCanPick] = useState(false);
    const [imageryReady, setImageryReady] = useState(false);
    const pickReady = useRef(false);
    const retryTiles = useRef<(() => void) | null>(null);
    const verify = useRef(onVerificationChange);
    const visiblePoint = useRef<DeliveryPoint | undefined>(points[0]);
    const refreshVerification = useRef<(() => void) | null>(null);
    const pointLatitude = points[0]?.latitude, pointLongitude = points[0]?.longitude;
    useEffect(() => {picker.current = onPick;}, [onPick]);
    useEffect(() => {userInteraction.current = onUserInteraction;}, [onUserInteraction]);
    useEffect(() => {verify.current = onVerificationChange;}, [onVerificationChange]);
    useEffect(() => {
        visiblePoint.current = pointLatitude == null || pointLongitude == null
            ? undefined : {latitude:pointLatitude,longitude:pointLongitude};
        refreshVerification.current?.();
    }, [pointLatitude,pointLongitude]);

    useEffect(() => {
        let stopped = false;
        let current: LeafletMap | undefined;
        // Actual user input, not Leaflet's programmatic zoom/move events, cancels stale GPS.
        const container = element.current;
        const interacted = () => userInteraction.current?.();
        const interactionEvents = ["pointerdown", "keydown", "wheel"];
        interactionEvents.forEach(event => container?.addEventListener(event, interacted, {capture:true, passive:true}));
        void import("leaflet").then(leaflet => {
            if (stopped || !element.current) return;
            const start = startingCenter.current ?? INDIA;
            const instance = current = leaflet.map(element.current, {scrollWheelZoom: false})
                .setView([start.latitude, start.longitude], startingCenter.current ? minimumZoom : 5);
            const states = new Map<string, "loading" | "loaded" | "failed">();
            const key = (coords: {x: number; y: number; z: number}) => coords.z + ":" + coords.x + ":" + coords.y;
            const updateCanPick = () => {
                if (stopped) return;
                const zoom = instance.getZoom();
                const bounds = instance.getPixelBounds();
                let ready = Number.isInteger(zoom), failed = false;
                for (let y = Math.floor(bounds.min!.y / 256); y < Math.ceil(bounds.max!.y / 256); y++) {
                    for (let x = Math.floor(bounds.min!.x / 256); x < Math.ceil(bounds.max!.x / 256); x++) {
                        const status = states.get(key({x, y, z: zoom}));
                        if (status !== "loaded") ready = false;
                        if (status === "failed") failed = true;
                    }
                }
                pickReady.current = ready && zoom >= minimumZoom;
                setCanPick(pickReady.current); setImageryReady(ready); setUnavailable(failed);
                const point = visiblePoint.current;
                verify.current?.(pickReady.current && point
                    && instance.getBounds().contains([point.latitude,point.longitude]) ? point : null);
            };
            refreshVerification.current = updateCanPick;
            const layer = leaflet.tileLayer(tiles, {
                maxZoom: 19,
                attribution: '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a>',
            });
            layer.on("tileloadstart", (event: TileEvent) => {states.set(key(event.coords), "loading"); updateCanPick();})
                .on("tileload", (event: TileEvent) => {states.set(key(event.coords), "loaded"); updateCanPick();})
                .on("tileerror", (event: TileErrorEvent) => {states.set(key(event.coords), "failed"); updateCanPick();})
                .on("tileunload", (event: TileEvent) => {states.delete(key(event.coords)); updateCanPick();})
                .on("load", updateCanPick).addTo(instance);
            retryTiles.current = () => {states.clear(); updateCanPick(); layer.redraw();};
            instance.on("move zoomend resize", updateCanPick);
            instance.on("click", event => {
                updateCanPick();
                if (readOnly || !pickReady.current) return;
                const point = instance.wrapLatLng(event.latlng);
                picker.current({latitude: point.lat, longitude: point.lng});
            });
            setMap({map: current, overlay: leaflet.layerGroup().addTo(current), leaflet});
        }).catch(() => {if (!stopped) {stopped=true; pickReady.current=false; retryTiles.current=null; refreshVerification.current=null; current?.remove(); current=undefined; setMap(undefined); setCanPick(false); setImageryReady(false); setUnavailable(true);verify.current?.(null);}});
        return () => {stopped = true; pickReady.current = false; retryTiles.current = null;
            interactionEvents.forEach(event => container?.removeEventListener(event, interacted, true));
            refreshVerification.current = null; verify.current?.(null); current?.remove();};
    }, [readOnly, initializationAttempt, minimumZoom]);

    const centreLatitude = center?.latitude;
    const centreLongitude = center?.longitude;
    useEffect(() => {
        if (!map || centreLatitude == null || centreLongitude == null) return;
        // Saved addresses and a fresh GPS fix can arrive after the map has mounted.
        map.map.setView([centreLatitude, centreLongitude], Math.max(minimumZoom, map.map.getZoom()), {animate: false});
    }, [map, centreLatitude, centreLongitude, minimumZoom, recenterRevision]);

    useEffect(() => {
        if (!map) return;
        const coordinates = points.map(({latitude, longitude}): [number, number] => [latitude, longitude]);
        map.overlay.clearLayers();
        if (features) {
            map.leaflet.geoJSON(features, {
                interactive: false,
                style: feature => {
                    const props = feature?.properties;
                    const color = props?.unavailable ? "#57534e" : props?.source === "FALLBACK_BUFFER" ? "#a16207"
                        : props?.kind === "pair" || props?.shared ? "#7c3aed"
                        : props?.published ? "#166455" : "#0369a1";
                    return {color, weight: props?.kind === "partition" ? 1 : 2,
                        fillOpacity: props?.kind === "partition" ? 0.06 : 0.12,
                        dashArray: props?.source === "FALLBACK_BUFFER" || props?.published === false ? "6 5" : undefined};
                },
                pointToLayer: (_, point) => map.leaflet.circleMarker(point,
                    {radius: 6, color: "#fff", weight: 2, fillColor: "#7a1625", fillOpacity: 1}),
            }).addTo(map.overlay);
        }
        if (previous && previous.length >= 3) {
            map.leaflet.polygon(previous.map(point => [point.latitude, point.longitude]),
                {color: "#68576c", dashArray: "5 6", fillOpacity: 0.06, interactive: false}).addTo(map.overlay);
        }
        if (boundary && coordinates.length > 1) {
            const style = {color: "#166455", fillOpacity: 0.18};
            (coordinates.length >= 3 ? map.leaflet.polygon(coordinates, style) : map.leaflet.polyline(coordinates, style))
                .addTo(map.overlay);
        }
        coordinates.forEach((point, index) => {
            if (boundary && onMovePoint) {
                const icon = map.leaflet.divIcon({
                    className: "delivery-map-vertex",
                    html: `<span style="display:grid;place-items:center;width:24px;height:24px;border-radius:50%;border:2px solid white;background:#166455;color:white;font-size:11px;font-weight:700">${index + 1}</span>`,
                    iconSize: [24, 24],
                    iconAnchor: [12, 12],
                });
                const marker = map.leaflet.marker(point, {icon, draggable: true, title: `Boundary point ${index + 1}`});
                marker.on("dragend", () => {
                    const position = map.map.wrapLatLng(marker.getLatLng());
                    onMovePoint(index, {latitude: position.lat, longitude: position.lng});
                }).addTo(map.overlay);
            } else if (!boundary && !readOnly) {
                const icon = map.leaflet.divIcon({
                    className: "delivery-location-pin",
                    iconSize: [34, 44],
                    iconAnchor: [17, 43],
                    html: `<svg width="34" height="44" viewBox="0 0 34 44" aria-hidden="true">
                        <path d="M17 2a15 15 0 0 0-15 15c0 11 15 25 15 25s15-14 15-25A15 15 0 0 0 17 2Z"
                            fill="#771e39" stroke="#fff" stroke-width="2.5" stroke-linejoin="round"/>
                        <circle cx="17" cy="17" r="5" fill="#fff"/>
                    </svg>`,
                });
                map.leaflet.marker(point, {icon, interactive: false, keyboard: false, title: "Delivery pin"})
                    .addTo(map.overlay);
            } else {
                map.leaflet.circleMarker(point, {radius: 7, color: "#fff", weight: 2, fillColor: "#166455", fillOpacity: 1, interactive: false})
                    .addTo(map.overlay);
            }
        });
    }, [boundary, features, map, onMovePoint, points, previous, readOnly]);

    return <div className="my-3 space-y-2">
        <div className="relative">
            <div ref={element} className="isolate h-72 w-full overflow-hidden rounded-xl border bg-stone-100"
                aria-label={mapLabel ?? (boundary ? "Delivery boundary map" : "Delivery location map")} />
            {!boundary && !readOnly && imageryReady && !unavailable && points.length === 0 &&
                <span aria-hidden="true" className="pointer-events-none absolute left-1/2 top-1/2 z-10 h-7 w-7 -translate-x-1/2 -translate-y-1/2 rounded-full border-2 border-[#8b1238] bg-white/70 shadow-md ring-2 ring-white"/>}
        </div>
        {!boundary && !readOnly && imageryReady && !unavailable && <p className="text-sm text-[#43434a]">{instruction ?? "Tap your doorstep on the map, or move the map to position the centre marker."}</p>}
        {!readOnly && !unavailable && !imageryReady && <p role="status">Loading street map…</p>}
        {!readOnly && !unavailable && imageryReady && !canPick && <p>Zoom in to select a street or building.</p>}
        {unavailable && <><p role="status">Map imagery is unavailable. Try again or use your location when available.</p>
            <button type="button" className="min-h-11 rounded-lg border bg-white px-4 font-semibold" onClick={() => {if (map) retryTiles.current?.(); else {setUnavailable(false);setInitializationAttempt(value=>value+1);}}}>Retry map</button></>}
        {!readOnly && <button type="button" disabled={!canPick || unavailable} className="min-h-11 w-full rounded-lg border border-[#8b1238] bg-white px-4 font-semibold text-[#8b1238] disabled:border-stone-400 disabled:text-stone-600"
            onClick={() => {
                if (!pickReady.current) return;
                const point = map?.map.wrapLatLng(map.map.getCenter());
                if (point) onPick({latitude: point.lat, longitude: point.lng});
            }}>{boundary ? "Add point at map centre" : "Use map centre"}</button>}
    </div>;
}
