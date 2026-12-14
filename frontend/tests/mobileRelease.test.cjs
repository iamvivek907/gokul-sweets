const test=require("node:test"),assert=require("node:assert/strict"),fs=require("node:fs"),vm=require("node:vm"),ts=require("typescript");
const exportsObject={};vm.runInNewContext(ts.transpileModule(fs.readFileSync("lib/mobileRelease.ts","utf8"),{compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022}}).outputText,{exports:exportsObject,URL});
const {parseAndroidRelease,testFlightLink}=exportsObject;
const manifest="https://releases.example.test/mobile/dev/latest.json",commit="a".repeat(40);
const metadata=()=>({build:4,version:"0.4.0-dev",publishedAt:"2026-12-14T00:00:00Z",commit,apps:Object.fromEntries(["staff","rider"].map(role=>[role,{url:`https://releases.example.test/mobile/dev/4-${commit}/app-${role}-dev.apk`,sha256:"b".repeat(64),bytes:12345}]))});
test("verified release metadata enables only two versioned same-origin signed APK URLs",()=>{assert.ok(parseAndroidRelease(metadata(),manifest));for(const bad of ["http://releases.example.test/app-staff-dev.apk","https://evil.example.test/app-staff-dev.apk","https://releases.example.test/mobile/dev/app-staff-dev.apk"]){const m=metadata();m.apps.staff.url=bad;assert.equal(parseAndroidRelease(m,manifest),null);}const broken=metadata();delete broken.apps.rider;assert.equal(parseAndroidRelease(broken,manifest),null);});
test("only valid TestFlight invitation URLs are displayed",()=>{assert.equal(testFlightLink("https://testflight.apple.com/join/Abc123"),"https://testflight.apple.com/join/Abc123");assert.equal(testFlightLink("https://testflight.apple.com.evil.test/join/Abc123"),null);assert.equal(testFlightLink(undefined),null);});
test("pending order and payment snapshots reject a different checkout generation",()=>{
 const storage=new Map();const window={localStorage:{getItem:k=>storage.get(k)??null,setItem:(k,v)=>storage.set(k,v)},dispatchEvent(){}};
 const load=(file)=>{const e={};vm.runInNewContext(ts.transpileModule(fs.readFileSync(file,"utf8"),{compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022}}).outputText,{exports:e,window,Event:class{}});return e;};
 const orders=load("lib/pendingOrderStorage.ts"),payments=load("lib/pendingPaymentStorage.ts");
 storage.set("gokul-customer-identity-revision","a");
 orders.savePendingOrder({orderId:1,orderNumber:"A",orderStatus:"PENDING_PAYMENT",branchId:1,pickupSlotId:2,totalAmount:100,reservationExpiresAt:"2026-12-14",createdAt:"2026-12-14",cartFingerprint:"cart"});
 payments.savePendingPayment({paymentId:1,orderNumber:"A",provider:"PHONEPE",paymentStatus:"PENDING",amount:100,currency:"INR",expiresAt:"2026-12-14",cartFingerprint:"cart"});
 assert.ok(orders.getPendingOrderSnapshot());assert.ok(payments.getPendingPaymentSnapshot());
 storage.set("gokul-customer-identity-revision","b");
 assert.equal(orders.getPendingOrderSnapshot(),"");assert.equal(payments.getPendingPaymentSnapshot(),"");
});
