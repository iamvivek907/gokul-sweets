import assert from "node:assert/strict";
import {createRequire} from "node:module";

const {chromium} = createRequire(import.meta.url)(process.env.PLAYWRIGHT_MODULE ?? "playwright");
const base = process.env.BROWSER_BASE ?? "http://127.0.0.1:3311";
const headers = {
    "Access-Control-Allow-Origin": base,
    "Access-Control-Allow-Credentials": "true",
    "Access-Control-Allow-Methods": "GET,POST,PUT,DELETE,OPTIONS",
    "Access-Control-Allow-Headers": "content-type,x-staff-csrf",
    "Access-Control-Expose-Headers": "X-Staff-CSRF",
};
const branch = "/api/admin/branches/1";
const zones = ["Main Road", "Market Road"].map((locality, index) => ({
    id: 11 + index, branchId: 1, locality, postalCode: "274406",
    revision: 0, active: true, riderPaused: false, opensAt: "10:00:00", closesAt: "20:00:00", productIds: [1],
}));
const browser = await chromium.launch({headless: true});
try {
    const page = await browser.newPage({viewport: {width: 390, height: 844}, serviceWorkers: "block"});
    let saves = 0;
    let owner = false, riderPhone = "", riderRevoked = false, riderRevision = 0;
    let savedSchedule = null;
    let recoverCalls = 0;
    let removeCalls = 0;
    let removeConflict = true;
    let remoteRemoval = false;
    let refreshedZoneReads = 0;
    let coverageReads = 0;
    let createCalls = 0;
    const menu = Array.from({length:125}, (_,i)=>({productId:i+1, productName:i===0?"Samosa":`Dish ${i+1}`}));
    let editCalls = 0;
    let manualSaved = null;
    let windowReads = 0;
    let releaseStale, staleStarted;
    const stale = new Promise(resolve => {releaseStale = resolve;});
    const staleRequest = new Promise(resolve => {staleStarted = resolve;});
    let releaseSave;
    let requestStarted;
    const saveResponse = new Promise(resolve => { releaseSave = resolve; });
    const started = new Promise(resolve => { requestStarted = resolve; });
    await page.route("**/api/**", async route => {
        const request = route.request();
        const path = new URL(request.url()).pathname;
        const json = data => route.fulfill({headers, json: data});
        if (request.method() === "OPTIONS") return route.fulfill({headers, status: 204});
        if (path === "/api/admin/auth/me") return route.fulfill({
            headers: {...headers, "X-Staff-CSRF": "test-csrf"},
            json: {staffId: 77, username: "manager", fullName: "Manager", roleName: owner ? "OWNER_ADMIN" : "MANAGER",
                branchIds: [1, 2], permissions: ["ORDER_VIEW", "BRANCH_MANAGE"]},
        });
        if (path === "/api/branches" || path === "/api/admin/branches") return json([
            {id: 1, name: "Gokul Tamkuhi Road"}, {id: 2, name: "Second branch"}, {id: 3, name: "Unassigned branch"},
        ]);
        if (path === "/api/branches/1") return json({id: 1, name: "Gokul Tamkuhi Road"});
        if (path === "/api/storefront/features") return json({deliveryLocalityCheck:true, deliveryCapacity:true});
        if (path.endsWith("/zones/generation")) {
            coverageReads++;
            return route.fulfill({headers,status:404,json:{}});
        }
        if (path === branch + "/delivery-zones") {
            if (request.method() === "POST") {
                createCalls++;
                assert.deepEqual(request.postDataJSON().productIds, menu.map(item=>item.productId));
                if (createCalls === 1) return route.fulfill({headers,status:409,json:{message:"A live zone already exists."}});
                return json({id:13,branchId:1,...request.postDataJSON(),revision:0});
            }
            if (remoteRemoval) {
                refreshedZoneReads++;
                return json(zones.filter(zone => zone.id !== 12));
            }
            return json(zones);
        }
        if (path === branch + "/delivery-zones/13" && request.method() === "PUT") {
            editCalls++;
            assert.equal(request.postDataJSON().expectedRevision,0);
            assert.deepEqual(request.postDataJSON().productIds, menu.map(item=>item.productId));
            return json({id:13,branchId:1,...request.postDataJSON(),revision:1});
        }
        if ((path === branch + "/delivery-zones/12" || path === branch + "/delivery-zones/13") && request.method() === "DELETE") {
            removeCalls++;
            assert.ok(new URL(request.url()).searchParams.has("expectedRevision"));
            if (removeConflict) return route.fulfill({headers, status:409, json:{message:"Zone has reservations."}});
            if (remoteRemoval) return route.fulfill({headers,status:404,json:{message:"Zone not found."}});
            return route.fulfill({headers,status:204});
        }
        if (path === branch + "/delivery-zones/products") return json(menu);
        if (path === branch + "/delivery-dispatch/rider-devices") return json([{riderId:1,name:"Test rider",active:true,presence:riderRevoked?"REVOKED":"ACTIVE",zones:[]}]);
        if (path === branch + "/workforce-otp/rider/1") {
            if (request.method() === "PUT") {
                assert.equal(request.postDataJSON().expectedRevision, riderRevision);
                riderPhone = "+91" + request.postDataJSON().phone;
                riderRevision++;
            }
            return json({phone:riderPhone,revision:riderRevision});
        }
        if (path === branch + "/delivery-dispatch/rider-devices/1" && request.method()==="DELETE") {
            riderPhone=""; riderRevoked=true; riderRevision++;
            return route.fulfill({headers,status:204});
        }
        if (path === branch + "/delivery-dispatch/riders") return json([{id:1, displayName:"Test rider",active:true}]);
        if (path === branch + "/delivery-zones/11/windows") {
            if (request.method() === "PUT") {
                manualSaved = {id:123, zoneId:11, reservedCount:0, ...request.postDataJSON()};
                return json(manualSaved);
            }
            windowReads++;
            if (windowReads === 2) {
                staleStarted();
                await stale;
                return json([]).catch(()=>{});
            }
            return json(manualSaved ? [manualSaved] : []);
        }
        if (path === branch + "/delivery-zones/11/recurring-windows") {
            if (request.method() === "PUT") {
                saves++;
                requestStarted();
                await saveResponse;
                savedSchedule = {id:99, zoneId:11, revision:0, ...request.postDataJSON()};
                return json(savedSchedule);
            }
            return json(savedSchedule ? [savedSchedule] : []);
        }
        if (path === branch + "/delivery-zones/11/recurring-windows/99/recover-legacy" && request.method() === "POST") {
            recoverCalls++;
            if (recoverCalls === 1) {
                assert.equal(request.postDataJSON().expectedRevision, 0);
                savedSchedule = {...savedSchedule, revision:1, weekdayMask:1};
                return route.fulfill({status:409, headers, json:{message:"Schedule changed"}});
            }
            assert.equal(request.postDataJSON().expectedRevision, 1);
            return json(2);
        }
        return json([]);
    });
    await page.goto(base + "/admin/delivery-dispatch/setup");
    const select = page.getByLabel("Branch", {exact:true});
    await select.locator("option", {hasText:"Gokul Tamkuhi Road"}).waitFor({state:"attached"});
    assert.deepEqual(await select.locator("option").allTextContents(), ["Gokul Tamkuhi Road", "Second branch"]);
    await page.getByRole("button", {name:"Coverage & schedule"}).click();
    await page.getByRole("button", {name:"Delivery schedule for Main Road"}).click();
    const region = page.getByRole("region", {name:"Recurring delivery schedule"});
    const add = region.getByRole("button",{name:"Add recurring window"});
    await add.click();
    const save = region.getByRole("button",{name:"Save recurring schedule"});
    assert.equal(await save.isDisabled(), true);
    await region.getByLabel("Test rider").check();
    await region.getByLabel("End (IST)").fill("09:00");
    await region.getByText("End time must be after start time.").waitFor();
    assert.equal(await save.isDisabled(), true);
    await region.getByLabel("End (IST)").fill("11:00");
    assert.equal(await save.isEnabled(), true);
    assert.equal(await add.isDisabled(), true);
    let confirmations = 0;
    page.on("dialog", dialog => { confirmations++; void dialog.dismiss(); });
    await page.getByRole("button",{name:"Close schedule"}).click();
    assert.equal(await save.isVisible(), true);
    await page.getByRole("button",{name:"Delivery schedule for Market Road"}).click();
    assert.equal(await save.isVisible(), true);
    await page.getByRole("button",{name:"Riders",exact:true}).click();
    assert.equal(await save.isVisible(), true);
    await select.selectOption("2");
    assert.equal(await select.inputValue(), "1");
    assert.equal(confirmations, 4);
    assert.equal(await region.getByLabel("End (IST)").inputValue(), "11:00");
    await save.click();
    await started;
    assert.equal(await region.getByRole("button",{name:"Saving…"}).isDisabled(), true);
    assert.equal(await region.getByLabel("End (IST)").isDisabled(), true);
    releaseSave();
    await region.getByText("Recurring schedule saved.",{exact:false}).waitFor();
    assert.equal(saves,1);
    await staleRequest;
    await page.getByText("Individual delivery windows",{exact:true}).click();
    await page.getByLabel("Service date",{exact:true}).fill("2026-12-23");
    await page.getByRole("button",{name:"Save delivery window"}).click();
    await page.getByText("Delivery window saved.",{exact:false}).waitFor();
    const savedWindow = page.getByRole("button",{name:/2026-12-23 · 10:00–11:00/});
    await savedWindow.waitFor();
    releaseStale();
    await page.waitForTimeout(200);
    assert.equal(await savedWindow.count(),1,"late list response cannot erase a successful manual save");
    await page.getByRole("button",{name:"Close schedule"}).click();
    await region.waitFor({state:"hidden"});
    assert.equal(confirmations,4);
    await page.getByRole("button",{name:"Delivery schedule for Main Road"}).click();
    await page.getByText("Individual delivery windows",{exact:true}).click();
    await page.getByLabel("Service date",{exact:true}).fill("2026-12-23");
    await page.getByRole("button",{name:"Close schedule"}).click();
    assert.equal(confirmations,5);
    assert.equal(await page.getByLabel("Service date",{exact:true}).inputValue(),"2026-12-23");
    await page.getByRole("button",{name:"Discard changes",exact:true}).click();
    await page.getByRole("button",{name:"Close schedule"}).click();
    await region.waitFor({state:"hidden"});
    assert.equal(confirmations,5);
    const remove = page.getByRole("button",{name:"Remove delivery zone Market Road"});
    await remove.click(); // existing dismiss handler
    assert.equal(removeCalls,0);
    page.removeAllListeners("dialog");
    page.on("dialog",dialog=>void dialog.accept());
    await remove.click();
    await page.getByRole("alert").filter({hasText:"Zone has reservations."}).waitFor();
    assert.equal(await remove.count(),1);
    removeConflict=false;
    const coverageBeforeRemoval = coverageReads;
    await remove.click();
    await page.getByText("Delivery zone removed. Order history is preserved.").waitFor();
    assert.equal(await remove.count(),0);
    assert.equal(await page.getByRole("button",{name:"Remove delivery zone Main Road"}).count(),1);
    assert.equal(removeCalls,2);
    await page.waitForFunction(() => document.querySelectorAll("button").length > 0);
    for (let i=0; i<30 && coverageReads===coverageBeforeRemoval; i++) await new Promise(resolve=>setTimeout(resolve,100));
    assert.ok(coverageReads > coverageBeforeRemoval,"coverage controls refresh after zone removal");
    await page.getByRole("button",{name:"New zone",exact:true}).click();
    await page.getByLabel("Locality",{exact:true}).fill("Market Road");
    await page.getByLabel("Six-digit PIN",{exact:true}).fill("274406");
    await page.getByLabel("Opens (IST)",{exact:true}).fill("10:00");
    await page.getByLabel("Closes (IST)",{exact:true}).fill("20:00");
    await page.getByLabel("Find a product").fill("Samosa");
    await page.getByRole("button",{name:"Select matching products",exact:true}).click();
    await page.getByText("Delivery menu · 1 of 125 eligible products selected",{exact:true}).waitFor();
    await page.getByRole("button",{name:"Select all eligible products (125)",exact:true}).click();
    await page.getByText("Delivery menu · 125 of 125 eligible products selected",{exact:true}).waitFor();
    await page.getByRole("button",{name:"Clear matching products",exact:true}).click();
    await page.getByText("Delivery menu · 124 of 125 eligible products selected",{exact:true}).waitFor();
    await page.getByRole("button",{name:"Select all eligible products (125)",exact:true}).click();
    await page.getByRole("button",{name:"Save zone",exact:true}).click();
    await page.getByRole("alert").filter({hasText:"A live zone already exists."}).waitFor();
    await page.getByRole("button",{name:"Save zone",exact:true}).click();
    await page.getByText("Zone saved. Review coverage", {exact:false}).waitFor();
    assert.equal(await page.getByRole("button",{name:"Remove delivery zone Market Road"}).count(),1);
    await page.getByLabel("Closes (IST)",{exact:true}).fill("19:00");
    await page.getByRole("button",{name:"Save zone",exact:true}).click();
    await page.getByText("Zone saved. Review coverage", {exact:false}).waitFor();
    assert.equal(createCalls,2);
    assert.equal(editCalls,1);
    remoteRemoval=true;
    await page.getByRole("button",{name:"Remove delivery zone Market Road"}).click();
    await page.getByText("This zone was already removed. Delivery zones refreshed.").waitFor();
    assert.equal(refreshedZoneReads,1);
    assert.equal(await page.getByRole("button",{name:"Remove delivery zone Market Road"}).count(),0);
    assert.equal(await page.getByRole("button",{name:"Remove delivery zone Main Road"}).count(),1);
    await page.getByRole("button",{name:"Delivery schedule for Main Road"}).click();
    await region.getByText("Recover older windows",{exact:true}).click();
    const recover = region.getByRole("button",{name:"Recover available riders"});
    page.removeAllListeners("dialog");
    page.on("dialog",dialog=>void dialog.dismiss());
    await recover.click();
    assert.equal(recoverCalls,0);
    page.removeAllListeners("dialog");
    page.on("dialog",dialog=>void dialog.accept());
    await recover.click();
    await region.getByRole("alert").filter({hasText:"The schedule changed."}).waitFor();
    await region.getByText("Mon · 1 orders per window",{exact:true}).waitFor();
    assert.equal(recoverCalls,1,"conflict must not automatically retry recovery");
    await region.getByText("Recover older windows",{exact:true}).click();
    await recover.click();
    await region.getByText("Recovered 2 rider availability entries in older windows.").waitFor();
    assert.equal(recoverCalls,2);
    owner=true;
    await page.goto(base + "/admin/delivery-dispatch/setup");
    await page.getByRole("button",{name:/Test rider/}).click();
    const phone = page.getByLabel("Registered mobile");
    await phone.fill("9876543205");
    await page.getByRole("button",{name:"Save mobile number"}).click();
    await page.getByText("Mobile sign-in registered.",{exact:true}).waitFor();
    assert.equal(riderPhone,"+919876543205");
    await page.getByText("Manage access",{exact:true}).click();
    await page.getByRole("button",{name:"Revoke phone",exact:true}).click();
    await page.getByText("Rider access updated.",{exact:true}).waitFor();
    await page.waitForFunction(()=>document.querySelector('input[type=tel]')?.value==="");
    assert.equal(riderPhone,"");
    console.log("Recurring schedules, large menu selection, rider phone registration and revocation passed.");
} finally {
    await browser.close();
}
