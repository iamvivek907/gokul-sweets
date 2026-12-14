import {parsePendingOrder} from "@/lib/pendingOrderStorage";

/** A browser-wide checkout claim stores only an opaque idempotency key and timestamps.
 * IndexedDB read/write transactions serialize separate tabs, including Safari and PWA windows.
 */
export type Claim = {key: string; mode: "pickup" | "delivery"; expiresAt: number; releaseKey?: string; proof?: string; recoverable?: boolean; scope?: string};
const databaseName = "gokul-checkout-coordination";
const lifetime = 45 * 60 * 1000;

function openDatabase(): Promise<IDBDatabase> {
    return new Promise((resolve, reject) => {
        const request = indexedDB.open(databaseName, 1);
        request.onupgradeneeded = () => request.result.createObjectStore("attempt");
        request.onsuccess = () => resolve(request.result);
        request.onerror = () => reject(new Error("Checkout recovery storage is unavailable. Reopen the app and try again."));
    });
}

/** Claims a logical order before posting. Same-key retries are safe across refresh. */
export async function claimCheckout(mode: Claim["mode"], key: string, metadata?: {releaseKey?: string; proof?: string; recoverable?: boolean; scope?: string}, isCurrent:()=>boolean=()=>true): Promise<void> {
    const database = await openDatabase();
    try {
        await new Promise<void>((resolve, reject) => {
            const tx = database.transaction("attempt", "readwrite");
            const store = tx.objectStore("attempt");
            let failure: Error | null = null;
            const slot=metadata?.scope?"account:"+metadata.scope:"current";
            const request = store.get(slot);
            request.onsuccess = () => {
                if(!isCurrent()){failure=new Error("Your account changed. Sign in again before checkout.");tx.abort();return;}
                // Check within the transaction: a previous tab saves pending state before releasing.
                if (parsePendingOrder(localStorage.getItem("gokul-pending-order") ?? "")) {
                    failure = new Error("Resume the existing payment before placing another order.");
                    tx.abort();
                    return;
                }
                const current = request.result as Claim | undefined;
                if (current && (current.recoverable || current.expiresAt > Date.now()) && (current.key !== key || current.mode !== mode)) {
                    failure = new Error("Another Gokul window has an unresolved checkout. Return to that window to recover it.");
                    tx.abort();
                    return;
                }
                store.put({...(current?.key===key&&current.mode===mode?current:{}),key,mode,expiresAt:Date.now()+lifetime,...metadata}, slot);
            };
            tx.oncomplete = () => resolve();
            tx.onabort = () => reject(failure ?? new Error("Could not safely reserve checkout."));
            tx.onerror = () => reject(new Error("Could not safely reserve checkout."));
        });
    } finally {database.close();}
}

/** Release only the attempt that has received an authoritative reservation or rejection. */
export async function releaseCheckout(key: string): Promise<void> {
    try {
        const database = await openDatabase();
        try {
            await new Promise<void>((resolve,reject) => {
                const tx = database.transaction("attempt","readwrite");
                const store = tx.objectStore("attempt");
                const request=store.openCursor();
                request.onsuccess=()=>{const cursor=request.result;if(cursor){if((cursor.value as Claim).key===key)cursor.delete();cursor.continue();}};
                tx.oncomplete=()=>resolve();
                tx.onabort=()=>reject(tx.error);
                tx.onerror=()=>reject(tx.error);
            });
        } finally {database.close();}
    } catch { /* Existing marker expires; never create a new reservation on a storage error. */ }
}

/** Reads only the opaque browser-wide recovery reference; no cart, phone or address is persisted. */
export async function readCheckoutClaim(scope?:string): Promise<Claim | null> {
    const database=await openDatabase();
    try {
        return await new Promise<Claim|null>((resolve,reject)=>{
            const tx=database.transaction("attempt","readonly");
            const request=tx.objectStore("attempt").get(scope?"account:"+scope:"current");
            request.onsuccess=()=>resolve((request.result as Claim|undefined)??null);
            request.onerror=()=>reject(request.error);
        });
    } finally{database.close();}
}

/** Applies a recovery response only while the exact account claim is still current.
 * The callback writes pending metadata before the claim is removed, under the same IDB transaction.
 */
export async function finishCheckoutRecovery(scope:string|undefined,key:string,isCurrent:()=>boolean,apply:()=>void):Promise<boolean>{
 const database=await openDatabase();
 try{return await new Promise<boolean>((resolve,reject)=>{
  const tx=database.transaction("attempt","readwrite"),store=tx.objectStore("attempt"),slot=scope?"account:"+scope:"current";
  let applied=false;const req=store.get(slot);
  req.onsuccess=()=>{
   if((req.result as Claim|undefined)?.key!==key||!isCurrent())return;
   try{apply();store.delete(slot);applied=true;}catch{tx.abort();}
  };
  tx.oncomplete=()=>resolve(applied);tx.onabort=()=>reject(new Error("Could not save checkout recovery."));tx.onerror=()=>reject(tx.error);
 });}finally{database.close();}
}
