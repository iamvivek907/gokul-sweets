import assert from "node:assert/strict";
import fs from "node:fs";
import {createRequire} from "node:module";
const require=createRequire(import.meta.url);
const {chromium}=require(process.env.PLAYWRIGHT_MODULE??"playwright");
const ts=require("typescript");
const source=fs.readFileSync("lib/checkoutClaim.ts","utf8")
    .replace(/import \{parsePendingOrder\} from [^;]+;/,'const parsePendingOrder = value => { try {return JSON.parse(value)} catch {return null} };');
const script=ts.transpileModule(source,{compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022}}).outputText;
const browser=await chromium.launch({headless:true,...(process.env.CHROMIUM_EXECUTABLE?{executablePath:process.env.CHROMIUM_EXECUTABLE,args:["--no-sandbox"]}:{})});
try {
    const context=await browser.newContext({serviceWorkers:"block"});
    await context.route("**/claim-probe",r=>r.fulfill({contentType:"text/html",body:"<!doctype html><title>Checkout claim probe</title>"}));
    const first=await context.newPage(),second=await context.newPage();
    for(const page of [first,second]){
        await page.goto((process.env.BROWSER_BASE??"http://127.0.0.1:3311")+"/claim-probe");
        await page.evaluate(code=>{const exports={};new Function("exports",code)(exports);window.checkoutClaim=exports;},script);
    }
    const results=await Promise.allSettled([
        first.evaluate(()=>window.checkoutClaim.claimCheckout("pickup","attempt-one")),
        second.evaluate(()=>window.checkoutClaim.claimCheckout("delivery","attempt-two"))
    ]);
    assert.equal(results.filter(r=>r.status==="fulfilled").length,1);
    const winner=results[0].status==="fulfilled"?first:second;
    const loser=winner===first?second:first;
    const key=winner===first?"attempt-one":"attempt-two";
    const mode=winner===first?"pickup":"delivery";
    await winner.evaluate(({mode,key})=>window.checkoutClaim.claimCheckout(mode,key),{mode,key});
    await winner.close();
    const orphaned=await loser.evaluate(()=>window.checkoutClaim.readCheckoutClaim());
    assert.equal(orphaned.key,key);
    assert.equal(orphaned.mode,mode);
    assert.equal(Object.hasOwn(orphaned,"customerPhone"),false);
    await assert.rejects(loser.evaluate(()=>window.checkoutClaim.claimCheckout("pickup","new-before-recovery")),/unresolved checkout/);
    await loser.evaluate(key=>window.checkoutClaim.releaseCheckout(key),key);
    await loser.evaluate(()=>window.checkoutClaim.claimCheckout("pickup","next-attempt"));
    await loser.evaluate(()=>{localStorage.setItem("gokul-pending-order",JSON.stringify({orderNumber:"GOKUL-1"}));return window.checkoutClaim.releaseCheckout("next-attempt");});
    await assert.rejects(loser.evaluate(()=>window.checkoutClaim.claimCheckout("delivery","new-attempt")),/existing payment/);
    await loser.evaluate(()=>{localStorage.removeItem("gokul-pending-order");});
    await loser.evaluate(()=>window.checkoutClaim.claimCheckout("pickup","account-a-attempt",{scope:"account-a",recoverable:true}));
    await loser.evaluate(()=>window.checkoutClaim.claimCheckout("pickup","account-b-attempt",{scope:"account-b",recoverable:true}));
    assert.equal((await loser.evaluate(()=>window.checkoutClaim.readCheckoutClaim("account-a"))).key,"account-a-attempt");
    assert.equal((await loser.evaluate(()=>window.checkoutClaim.readCheckoutClaim("account-b"))).key,"account-b-attempt");
    assert.equal(await loser.evaluate(()=>window.checkoutClaim.finishCheckoutRecovery("account-a","account-a-attempt",()=>false,()=>{throw Error("stale recovery applied");})),false);
    assert.equal((await loser.evaluate(()=>window.checkoutClaim.readCheckoutClaim("account-a"))).key,"account-a-attempt");
    assert.equal(await loser.evaluate(()=>window.checkoutClaim.finishCheckoutRecovery("account-b","account-b-attempt",()=>true,()=>{})),true);
    assert.equal(await loser.evaluate(()=>window.checkoutClaim.readCheckoutClaim("account-b")),null);
    await assert.rejects(loser.evaluate(()=>window.checkoutClaim.claimCheckout("pickup","stale-attempt",{scope:"account-b"},()=>false)),/account changed/);
    await context.close();
    console.log("Cross-tab checkout claim and payment recovery passed.");
} finally {await browser.close();}
