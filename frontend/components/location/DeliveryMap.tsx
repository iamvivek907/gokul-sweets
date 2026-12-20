"use client";

import {useEffect, useRef, useState} from "react";
import type {LayerGroup, Map as LeafletMap} from "leaflet";
import "leaflet/dist/leaflet.css";

export type DeliveryPoint = {latitude: number; longitude: number};

const INDIA: DeliveryPoint = {latitude: 23, longitude: 80};
const tiles = "https://tile.openstreetmap.org/{z}/{x}/{y}.png";

export default function DeliveryMap({center, points, boundary = false, onPick}: {
    center?: DeliveryPoint;
    points: DeliveryPoint[];
    boundary?: boolean;
    onPick: (point: DeliveryPoint) => void;
}) {
    const element = useRef<HTMLDivElement>(null);
    const picker = useRef(onPick);
    const startingCenter = useRef(center);
    const [map, setMap] = useState<{map: LeafletMap; overlay: LayerGroup; leaflet: typeof import("leaflet")}>();
    const [unavailable, setUnavailable] = useState(false);
    const [canPick, setCanPick] = useState(false);
    useEffect(() => {picker.current = onPick;}, [onPick]);

    useEffect(() => {
        let stopped = false;
        let current: LeafletMap | undefined;
        let imagery = false;
        void import("leaflet").then(leaflet => {
            if (stopped || !element.current) return;
            const start = startingCenter.current ?? INDIA;
            current = leaflet.map(element.current, {scrollWheelZoom: false})
                .setView([start.latitude, start.longitude], startingCenter.current ? 14 : 5);
            const updateCanPick = () => setCanPick(imagery && (current?.getZoom() ?? 0) >= 14);
            current.on("zoomend", updateCanPick);
            leaflet.tileLayer(tiles, {
                maxZoom: 19,
                attribution: '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a>',
            }).on("tileerror", () => {setUnavailable(true);})
                .on("tileload", () => {imagery = true; setUnavailable(false); updateCanPick();}).addTo(current);
            current.on("click", event => {
                if (!imagery || (current?.getZoom() ?? 0) < 14) return;
                const point = current?.wrapLatLng(event.latlng);
                if (point) picker.current({latitude: point.lat, longitude: point.lng});
            });
            setMap({map: current, overlay: leaflet.layerGroup().addTo(current), leaflet});
        }).catch(() => {if (!stopped) setUnavailable(true);});
        return () => {stopped = true; current?.remove();};
    }, []);

    useEffect(() => {
        if (!map) return;
        const coordinates = points.map(({latitude, longitude}): [number, number] => [latitude, longitude]);
        map.overlay.clearLayers();
        if (boundary && coordinates.length > 1) {
            const style = {color: "#166455", fillOpacity: 0.18};
            (coordinates.length >= 3 ? map.leaflet.polygon(coordinates, style) : map.leaflet.polyline(coordinates, style))
                .addTo(map.overlay);
        }
        for (const point of coordinates) {
            map.leaflet.circleMarker(point, {radius: 7, color: "#fff", weight: 2, fillColor: "#166455", fillOpacity: 1})
                .addTo(map.overlay);
        }
    }, [boundary, map, points]);

    return <div className="my-3 space-y-2">
        <div ref={element} className="isolate h-72 w-full overflow-hidden rounded-xl border bg-stone-100"
            aria-label={boundary ? "Delivery boundary map" : "Delivery location map"} />
        {!unavailable && !canPick && <p>Zoom in to select a street or building.</p>}
        {unavailable && <p role="status">Map imagery is unavailable. Try again or use your location when available.</p>}
        <button type="button" disabled={!canPick || unavailable} className="min-h-11 rounded-lg border bg-white px-4 font-semibold"
            onClick={() => {
                const point = map?.map.wrapLatLng(map.map.getCenter());
                if (point) onPick({latitude: point.lat, longitude: point.lng});
            }}>{boundary ? "Add point at map centre" : "Use map centre"}</button>
    </div>;
}
