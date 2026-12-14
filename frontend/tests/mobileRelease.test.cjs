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
const {parseGithubAndroidReleases,appStoreLink}=exportsObject;
function githubRelease(build,sha="a".repeat(40)){
 const tag=`gokul-android-dev-${build}-${sha}`;
 const body={build,version:"0.4.0-dev",commit:sha,signerSha256:"c".repeat(64),apps:Object.fromEntries(["staff","rider"].map(role=>[role,{bytes:12345,sha256:"b".repeat(64)}]))};
 return {tag_name:tag,draft:false,prerelease:true,published_at:"2026-12-15T00:00:00Z",body:JSON.stringify(body),assets:["staff","rider"].map(role=>({name:`app-${role}-dev.apk`,state:"uploaded",size:12345,digest:"sha256:"+"b".repeat(64),browser_download_url:`https://github.com/iamvivek907/gokul-sweets/releases/download/${tag}/app-${role}-dev.apk`}))};
}
test("versioned public releases select the highest complete signed build, not draft or latest unrelated tag",()=>{
 const good=githubRelease(1000001),newer=githubRelease(1000002,"d".repeat(40)),draft=githubRelease(1000003);draft.draft=true;
 const unrelated=githubRelease(1000004);unrelated.tag_name="v9";
 assert.equal(parseGithubAndroidReleases([draft,good,unrelated,newer]).build,1000002);
 newer.assets.pop();assert.equal(parseGithubAndroidReleases([newer,draft,good]).build,1000001);
});
test("inconsistent digest, asset URL, role, or incomplete release is rejected",()=>{
 for(const field of ["digest","size","state","browser_download_url"]){const r=githubRelease(1000001);r.assets[0][field]="invalid";assert.equal(parseGithubAndroidReleases([r]),null);}
 const r=githubRelease(1000001);r.body="{}";assert.equal(parseGithubAndroidReleases([r]),null);
});
test("App Store links must point to an actual app ID on Apple's HTTPS domain",()=>{
 assert.equal(appStoreLink("https://apps.apple.com/in/app/gokul-staff/id123456789"),"https://apps.apple.com/in/app/gokul-staff/id123456789");
 assert.equal(appStoreLink("https://apps.apple.com.evil.test/in/app/id123"),null);
 assert.equal(appStoreLink("https://apps.apple.com/in/app/id123?redirect=evil"),null);
 assert.equal(appStoreLink("https://testflight.apple.com/join/Abcd"),null);
});
test("catalogue shares the same published build with the website and native clients, but not production",async()=>{
 const e={},env={NEXT_PUBLIC_API_URL:"https://api-dev.gokulsweets.in"};let calls=0,available=[githubRelease(1000001)];
 vm.runInNewContext(ts.transpileModule(fs.readFileSync("lib/androidReleaseCatalogue.ts","utf8"),{compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022}}).outputText,{exports:e,require:()=>exportsObject,URL,AbortSignal,process:{env},fetch:async(url,options)=>{calls++;assert.equal(url,exportsObject.GOKUL_ANDROID_RELEASE_API);assert.equal(options.next.revalidate,300);return {ok:true,json:async()=>available};}});
 assert.equal((await e.latestAndroid()).build,1000001);
 available=[githubRelease(1000001),githubRelease(1000002,"d".repeat(40))];
 assert.equal((await e.latestAndroid()).build,1000002);
 env.NEXT_PUBLIC_API_URL="https://api.gokulsweets.in";assert.equal(await e.latestAndroid(),null);assert.equal(calls,2);
});
