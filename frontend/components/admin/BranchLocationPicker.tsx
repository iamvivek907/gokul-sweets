"use client";

import {useEffect, useRef, useState} from "react";
import DeliveryMap, {type DeliveryPoint} from "@/components/location/DeliveryMap";

const samePin = (a: DeliveryPoint | null, b: DeliveryPoint | null) =>
    !!a && !!b && a.latitude === b.latitude && a.longitude === b.longitude;

export default function BranchLocationPicker({value, disabled, open, onOpenChange, onConfirm}: {
    value: DeliveryPoint | null;
    disabled: boolean;
    open: boolean;
    onOpenChange: (open: boolean) => void;
    onConfirm: (point: DeliveryPoint) => void;
}) {
    const [pin, setPin] = useState<DeliveryPoint | null>(value);
    const [center, setCenter] = useState<DeliveryPoint | undefined>(value ?? undefined);
    const [visible, setVisible] = useState<DeliveryPoint | null>(null);
    const [gps, setGps] = useState("");
    const [recenterRevision, setRecenterRevision] = useState(0);
    const gpsPending = useRef(false);
    const generation = useRef(0);
    useEffect(() => () => {generation.current++;}, []);
    function close() {
        generation.current++;
        gpsPending.current = false;
        onOpenChange(false);
        setVisible(null);
        setGps("");
    }
    function cancelPendingGps() {
        if (!gpsPending.current) return;
        generation.current++;
        gpsPending.current = false;
        setGps("");
    }
    function locate() {
        const request = ++generation.current;
        gpsPending.current = true;
        setGps("Finding your location…");
        if (!navigator.geolocation) {gpsPending.current = false; setGps("Location is unavailable. Find the shop on the map."); return;}
        navigator.geolocation.getCurrentPosition(position => {
            if (request !== generation.current) return;
            gpsPending.current = false;
            const {latitude, longitude, accuracy} = position.coords;
            if (!Number.isFinite(latitude) || !Number.isFinite(longitude) || Math.abs(latitude) > 85 || Math.abs(longitude) > 180) {
                setGps("Location is unavailable. Find the shop on the map."); return;
            }
            setCenter({latitude, longitude});
            setRecenterRevision(value => value + 1);
            setGps(Number.isFinite(accuracy) ? `GPS accuracy ±${Math.ceil(accuracy)} m. Select the actual rider entrance on the map.` : "Select the actual rider entrance on the map.");
        }, () => {
            if (request === generation.current) {gpsPending.current = false; setGps("Unable to use GPS. Find the shop on the map.");}
        }, {enableHighAccuracy:true, maximumAge:0, timeout:10000});
    }
    return <section aria-label="Branch location" className="space-y-3 rounded-xl border border-stone-200 bg-white p-4 text-stone-900">
        <div className="flex flex-wrap items-center justify-between gap-2">
            <h3 className="font-semibold">Branch location</h3>
            <span className="text-sm font-medium">{value ? "Location selected" : "No location selected"}</span>
        </div>
        <p className="text-sm text-stone-700">Select the actual shop entrance where riders collect orders. This pin is used for directions and road coverage. Saving a changed location requires a new coverage review.</p>
        {!open ? <button type="button" disabled={disabled} className="min-h-11 rounded-lg border border-[#8b1238] px-4 font-semibold text-[#8b1238]" onClick={() => {
            generation.current++; gpsPending.current = false; setGps(""); setPin(value); setCenter(value ?? undefined); setVisible(null); onOpenChange(true);
        }}>{value ? "Review or change location on map" : "Choose branch location on map"}</button> : <>
            <button type="button" disabled={disabled} className="min-h-11 rounded-lg border border-stone-400 px-4 font-semibold" onClick={locate}>Find my current location</button>
            {gps && <p role="status" className="text-sm">{gps}</p>}
            <DeliveryMap center={center} points={pin ? [pin] : []} minimumZoom={17} mapLabel="Branch entrance map"
                instruction="Zoom in to street level and tap the actual rider pickup entrance."
                recenterRevision={recenterRevision} onUserInteraction={cancelPendingGps}
                onPick={point => {generation.current++; gpsPending.current = false; setGps(""); if (!samePin(pin, point)) {setVisible(null); setPin(point);}}} onVerificationChange={setVisible}/>
            <div className="flex flex-wrap gap-2">
                <button type="button" disabled={disabled || !samePin(pin, visible)} className="min-h-11 rounded-lg bg-[#8b1238] px-4 font-semibold text-white disabled:bg-stone-200 disabled:text-stone-600" onClick={() => {
                    if (disabled || !pin || !samePin(pin, visible)) return;
                    onConfirm(value && samePin(pin, value) ? value : {latitude:Number(pin.latitude.toFixed(7)), longitude:Number(pin.longitude.toFixed(7))}); close();
                }}>Confirm branch entrance</button>
                <button type="button" className="min-h-11 rounded-lg border border-stone-400 px-4 font-semibold" onClick={close}>Cancel</button>
            </div>
            <p className="text-sm text-stone-700">Confirm the pin, then save the branch to apply it. GPS only helps centre the map.</p>
        </>}
    </section>;
}
