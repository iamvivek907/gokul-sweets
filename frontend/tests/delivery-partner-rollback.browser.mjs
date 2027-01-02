import assert from "node:assert/strict";
import {mkdir} from "node:fs/promises";
import {createRequire} from "node:module";

const {chromium} = createRequire(import.meta.url)(process.env.PLAYWRIGHT_MODULE ?? "playwright");
const base = process.env.BROWSER_BASE ?? "http://127.0.0.1:3311";
const dispatch = "/api/admin/branches/1/delivery-dispatch";
const booking = {orderId: 17, key: "83c15ba5-f574-4dce-8d1c-c6daf6656b10",
    reference: "PARTNER-17", state: "COLLECTED"};
const headers = {
    "Access-Control-Allow-Origin": base,
    "Access-Control-Allow-Credentials": "true",
    "Access-Control-Allow-Methods": "GET,PUT,PATCH,OPTIONS",
    "Access-Control-Allow-Headers": "content-type,x-staff-csrf",
    "Access-Control-Expose-Headers": "X-Staff-CSRF",
};
const browser = await chromium.launch({headless: true});
try {
    const page = await browser.newPage({viewport: {width: 390, height: 900}});
    // Deterministic map imagery: the editor can select points without calling a remote tile provider.
    await page.route("https://tile.openstreetmap.org/**", route => route.fulfill({
        contentType:"image/png",body:Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAAC0lEQVR4nGP4DwQACfsD/fteaysAAAAASUVORK5CYII=","base64"),
    }));
    let returned = false;
    let reprepare = false;
    let branchRace = false;
    let routingReady = false;
    let strictReady = false;
    let owner = false, pricingMode = "STRICT_COST", pricingWrites = 0, pricingRevision = 0, economicsDisabled = false, boundaryReady = true, tierEnabled = true;
    let branchAccepting = true, productsReady = true, incompatiblePricingTiers = [];
    let mapUnavailable = false;
    let published = false, coverageStatus = "ACTIVE", tierFee = 0, tierMinimum = 0, holdTierReload = false, releaseTierReload;
    const tierReload = new Promise(resolve => {releaseTierReload = resolve;});
    let draftVersion = "draft-2", publishedVersion;
    let releaseOld;
    let oldRequested;
    const oldResponse = new Promise(resolve => {releaseOld = resolve;});
    const oldRequest = new Promise(resolve => {oldRequested = resolve;});
    const row = (id, name) => ({orderId:id, orderNumber:name, windowId:1, date:"2026-12-22",
        start:"14:00", end:"15:00", orderStatus:"READY_FOR_DELIVERY", riderId:null,
        state:null, preferredArrival:"14:30:00", customerPhone:"9000000000", address:"Test address"});
    await page.route("**/api/**", async route => {
        const request = route.request();
        const path = new URL(request.url()).pathname;
        if (request.method() === "OPTIONS") return route.fulfill({status: 204, headers});
        if (path === "/api/admin/auth/me") {
            return route.fulfill({headers: {...headers, "X-Staff-CSRF": "test-csrf"}, json: {
                staffId: 1, username: "supervisor", fullName: "Branch supervisor",
                roleName: owner ? "OWNER_ADMIN" : "MANAGER", branchIds: [1, 2],
                permissions: ["ORDER_VIEW", "BRANCH_MANAGE", "ORDER_CONFIRM_DELIVERY", "ORDER_DISPATCH_DELIVERY", "ORDER_START_PREPARATION"],
            }});
        }
        if (path === "/api/storefront/features") {
            return route.fulfill({headers,json:{deliveryLocalityCheck:true}});
        }
        if (path === "/api/admin/branches/2/zones/generation") {
            if(holdTierReload) await tierReload;
            return route.fulfill({headers,json:{state:"READY",draft_id:draftVersion,published_id:published?publishedVersion:undefined,mode:published&&coverageStatus!=="REVIEW_ONLY"?"PILOT":"SHADOW",max_ride_mins:30,operating_zone_id:null,operating_zones:[{id:22,locality_key:"Tamkuhi Road",postal_code:"274406"}],tiers:published?[{tier:1,enabled:tierEnabled,fee:tierFee,minimum:tierMinimum,zone_id:1},{tier:2,enabled:true,fee:15,minimum:50,zone_id:2},{tier:3,enabled:false,fee:0,minimum:0}]:[],pricing_mode:pricingMode,pricing_revision:pricingRevision,strict_restore_ready:strictReady,cost_snapshot_status:"MISSING_COST_INPUTS",pricing_ready:economicsDisabled?coverageStatus==="REVIEW_ONLY":pricingMode==="PUBLISHED_TIER",incompatible_pricing_tiers:incompatiblePricingTiers,cost_status:economicsDisabled?"DISABLED":incompatiblePricingTiers.length?"READY":"MISSING_COST_VERSION",checkout_enabled:true,branch_accepting_orders:branchAccepting,active_zone_ready:true,zone_unpaused_ready:true,products_ready:productsReady,boundary_required:true,boundary_ready:boundaryReady,eligible_zone_ready:boundaryReady&&branchAccepting&&productsReady,within_hours:true,capacity_today:boundaryReady&&branchAccepting&&productsReady,coverage_status:published?coverageStatus:"REVIEW_ONLY",routing_configured:routingReady,routing_verified:routingReady,draft_has_verified_geometry:routingReady}});
        }
        if (path === "/api/admin/branches") return route.fulfill({headers,json:[{id:1,name:"Branch 1"},{id:2,name:"Branch 2"}]});
        if (path === "/api/admin/branches/2/zones/pricing" && request.method()==="PUT") {
            const body=request.postDataJSON();
            if(body.mode==="STRICT_COST"){
                assert.equal(body.expectedRevision,pricingRevision);
                assert.equal(strictReady,true);
                pricingMode="STRICT_COST"; pricingWrites++; pricingRevision++;
                return route.fulfill({headers,status:204});
            }
            assert.deepEqual(body, {mode:"PUBLISHED_TIER",expectedRevision:pricingRevision,tiers:[{tier:1,enabled:true,fee:37.5,minimum:100},{tier:2,enabled:true,fee:15,minimum:50},{tier:3,enabled:false,fee:0,minimum:0}],replacementTiers:[{tier:1,enabled:true,fee:50,minimum:100},{tier:2,enabled:true,fee:15,minimum:50},{tier:3,enabled:false,fee:0,minimum:0}]});
            tierFee=50;
            pricingMode="PUBLISHED_TIER"; pricingWrites++; pricingRevision++;
            return route.fulfill({headers,status:204});
        }
        if(path==="/api/admin/zones/1/status" && request.method()==="PATCH"){
            const body=request.postDataJSON();
            assert.deepEqual(body.expected,{enabled:tierEnabled,fee:tierFee,minimum:tierMinimum,pricingMode,publishedVersion,pricingRevision});
            if (pricingMode==="PUBLISHED_TIER" && !owner) {
                assert.equal(body.fee,tierFee);
                assert.equal(body.minimum,tierMinimum);
            }
            pricingRevision++; tierEnabled=body.enabled; tierFee=body.fee; tierMinimum=body.minimum; holdTierReload=true;
            return route.fulfill({headers,status:204});
        }
        if (path === "/api/admin/topology/map") {
            if(mapUnavailable) return route.fulfill({headers,status:503,json:{}});
            const features=[{type:"Feature",geometry:{type:"Point",coordinates:[84,26]},properties:{kind:"branch",branchId:2}}];
            if(routingReady)features.push({type:"Feature",geometry:{type:"Polygon",coordinates:[[[84,26],[84.01,26],[84.01,26.01],[84,26]]]},properties:{kind:"tier",branchId:2,version:draftVersion,source:"VALHALLA",tier:1,zoneId:published&&draftVersion!==publishedVersion?3:1,published:published&&draftVersion===publishedVersion}});
            if(published&&draftVersion!==publishedVersion)features.push({type:"Feature",geometry:{type:"Polygon",coordinates:[[[84,26],[84.01,26],[84.01,26.01],[84,26]]]},properties:{kind:"tier",branchId:2,version:publishedVersion,source:"VALHALLA",tier:1,zoneId:1,published:true}});
            if(published)features.push({type:"Feature",geometry:{type:"Polygon",coordinates:[[[84,26],[84.02,26],[84.02,26.02],[84,26]]]},properties:{kind:"tier",branchId:2,version:publishedVersion,source:"VALHALLA",tier:2,zoneId:2,published}});
            return route.fulfill({headers,json:{type:"FeatureCollection",features}});
        }
        if (branchRace && path === dispatch) {
            oldRequested();
            await oldResponse;
            return route.fulfill({headers, json:[row(101,"OLD-BRANCH-101")]}).catch(()=>{});
        }
        if (branchRace && path === dispatch + "/riders") {
            return route.fulfill({headers, json:[]});
        }
        if (path === "/api/admin/branches/2/delivery-dispatch/operations") {
            return route.fulfill({headers, json:{checkout:{paused:false,reason:""}, cases:[],
                audit:[], bookings:[], bookingOrderNumbers:{}, pilotEnabled:false}});
        }
        if (path === "/api/admin/branches/2/delivery-dispatch/operations/expired-returns") {
            return route.fulfill({headers, json:{orders:[],next:null}});
        }
        if (path === "/api/admin/branches/2/delivery-dispatch") {
            return route.fulfill({headers, json:[row(202,"NEW-BRANCH-202")]});
        }
        if (path === dispatch || path === dispatch + "/riders") {
            return route.fulfill({headers, status: 404, json: {message: "Dispatch pilot is off"}});
        }
        if (path === dispatch + "/operations") {
            return route.fulfill({headers, json: {
                checkout: {paused: false, reason: ""}, cases: [], audit: [],
                bookings: returned ? [] : [booking],
                bookingOrderNumbers: returned ? {} : {17: "DEV-DELIVERY-17"}, pilotEnabled: false,
            }});
        }
        if (path === dispatch + "/operations/expired-returns") {
            const query = new URL(request.url()).searchParams.get("query");
            return route.fulfill({headers, json: {
                orders: query === "DEV-RETURN-900" && !reprepare ? [{orderId: 900, orderNumber: query}] : [],
                next: null,
            }});
        }
        if (path === dispatch + "/operations/orders/900/reprepare" && request.method() === "PUT") {
            assert.deepEqual(request.postDataJSON(), {reason: "Holding limit elapsed"});
            reprepare = true;
            return route.fulfill({headers, status: 204});
        }
        if (path === dispatch + "/operations/orders/17/partner" && request.method() === "PUT") {
            assert.deepEqual(request.postDataJSON(), {
                key: booking.key, reference: booking.reference, state: "RETURNED",
                reason: "Branch received the parcel", expectedBooking: booking,
            });
            returned = true;
            return route.fulfill({headers, json: {...booking, state: "RETURNED"}});
        }
        return route.fulfill({headers, json: []});
    });
    await page.goto(base + "/admin/delivery-dispatch");
    await page.getByText("Dispatch board is unavailable.", {exact: false}).waitFor();
    await page.getByLabel("Partner booking order").selectOption({label: "DEV-DELIVERY-17"});
    await page.getByLabel("Partner booking status").selectOption("RETURNED");
    await page.getByLabel("Partner update reason").fill("Branch received the parcel");
    await page.getByRole("button", {name: "Record partner update"}).click();
    await page.getByText("Dispatch record updated.", {exact: true}).waitFor();
    await page.getByLabel("Find returned order").fill("DEV-RETURN-900");
    await page.getByRole("button", {name: "Find returned order"}).click();
    await page.getByLabel("Fresh preparation reason for DEV-RETURN-900").fill("Holding limit elapsed");
    await page.getByRole("button", {name: "Send back to kitchen"}).click();
    await page.getByLabel("Fresh preparation reason for DEV-RETURN-900").waitFor({state: "hidden"});
    assert.equal(reprepare, true);
    assert.equal(returned, true);
    assert.equal(await page.getByRole("button", {name: "Pause new delivery checkout"}).count(), 0);
    branchRace = true;
    await page.getByRole("heading", {name:"Live operations"}).locator("../..").getByRole("button", {name:"Refresh",exact:true}).click();
    await oldRequest;
    await page.getByLabel("Branch",{exact:true}).selectOption("2");
    await page.getByText("NEW-BRANCH-202",{exact:true}).waitFor();
    await page.getByText("Preferred arrival: 14:30 IST (not guaranteed)",{exact:true}).waitFor();
    await mkdir("/tmp/gokul-layouts", {recursive:true});
    await page.screenshot({path:"/tmp/gokul-layouts/delivery-dispatch-390.png",fullPage:true});
    releaseOld();
    await page.waitForTimeout(200);
    assert.equal(await page.getByText("OLD-BRANCH-101",{exact:true}).count(),0);
    assert.equal(await page.getByText("NEW-BRANCH-202",{exact:true}).count(),1);
    await page.getByRole("link",{name:"Set up riders and delivery zones"}).click();
    await page.getByRole("button",{name:"Coverage & schedule"}).click();
    const readiness=page.getByLabel("Coverage readiness");
    await readiness.getByText("Coverage is not ready",{exact:true}).waitFor();
    const reviewAction=readiness.getByRole("button",{name:"Review & publish coverage"});
    assert.equal(await reviewAction.isDisabled(),true);
    assert.equal(await reviewAction.evaluate(node=>getComputedStyle(node).opacity),"1","blocked approval remains readable");
    const diagnostics=readiness.locator("details");
    assert.equal(await diagnostics.evaluate(node=>node.open),false);
    await diagnostics.locator("summary").click();
    await readiness.getByText("Routing service: Missing",{exact:true}).waitFor();
    await readiness.getByText("PostGIS spatial schema: Ready",{exact:true}).waitFor();
    await page.getByText("Draft generated · road routes unavailable",{exact:true}).waitFor();
    const coverage=page.getByRole("region",{name:"Automated coverage"});
    routingReady=true;
    await coverage.getByRole("button",{name:"Refresh",exact:true}).click();
    await readiness.getByText("Coverage is ready for review",{exact:true}).waitFor();
    await readiness.getByRole("button",{name:"Review & publish coverage"}).click();
    const publish=coverage.getByRole("button",{name:"Publish coverage",exact:true});
    assert.equal(await publish.isEnabled(),true);
    const confirmation = coverage.getByRole("group",{name:"Confirm coverage change"});
    assert.equal(await confirmation.evaluate(node=>{const box=node.getBoundingClientRect();return box.top<innerHeight && box.bottom>0}),true,"confirmation is visible alongside approval");
    draftVersion="draft-3";
    await coverage.getByRole("button",{name:"Refresh",exact:true}).click();
    await readiness.getByText("Coverage is ready for review",{exact:true}).waitFor();
    assert.equal(await publish.isDisabled(),true,"a newer draft invalidates the old review");
    await coverage.getByRole("button",{name:"Cancel",exact:true}).click();
    await coverage.getByRole("button",{name:"Draw a manual border"}).click();
    const saveBorder=coverage.getByRole("button",{name:"Save draft border"});
    const addPoint=coverage.getByRole("button",{name:"Add point at map centre"});
    await addPoint.waitFor();
    for(let point=0;point<3;point++) await addPoint.click();
    assert.equal(await saveBorder.isEnabled(),true,"a current draft with three points is editable");
    assert.equal(await coverage.getByRole("button",{name:"Generate road zones"}).isDisabled(),true,"generation cannot discard an unsaved border");
    assert.equal(await reviewAction.isDisabled(),true,"publication cannot discard an unsaved border");
    page.once("dialog",dialog=>dialog.dismiss());
    await page.getByRole("button",{name:"Riders",exact:true}).click();
    assert.equal(await saveBorder.isEnabled(),true,"cancelled tab navigation preserves the drawn border");
    page.once("dialog",dialog=>dialog.dismiss());
    await page.getByLabel("Branch",{exact:true}).selectOption("1");
    assert.equal(await page.getByLabel("Branch",{exact:true}).inputValue(),"2","cancelled branch change preserves selected branch");
    assert.equal(await saveBorder.isEnabled(),true,"cancelled branch change preserves the border");
    page.once("dialog",dialog=>dialog.dismiss());
    await page.getByRole("link",{name:"Back to Delivery dispatch"}).click();
    assert.equal(await saveBorder.isEnabled(),true,"cancelled link navigation preserves the drawn border");
    draftVersion="draft-4";
    await coverage.getByRole("button",{name:"Refresh",exact:true}).click();
    await coverage.getByText("Coverage changed while you were drawing.",{exact:false}).waitFor();
    assert.equal(await coverage.getByRole("button",{name:"Save draft border"}).isDisabled(),true);
    await coverage.getByRole("button",{name:"Cancel",exact:true}).click();
    published=true; publishedVersion=draftVersion;
    await coverage.getByRole("button",{name:"Refresh",exact:true}).click();
    await readiness.getByText("Coverage published",{exact:true}).waitFor();
    assert.equal(await reviewAction.count(),0,"published coverage must not offer duplicate publication");
    assert.equal(await diagnostics.evaluate(node=>node.open),false,"advanced diagnostics collapse after publication");
    await readiness.getByRole("link",{name:"Zones, products & schedules"}).waitFor();
    assert.equal(await page.locator("#delivery-zones").count(),1,"zone shortcut has a real target");
    assert.equal(await page.locator("#coverage-checkout-mode").count(),1,"checkout shortcut has a real target");
    await readiness.getByText("Coverage alone does not confirm",{exact:false}).waitFor();
    await diagnostics.locator("summary").click();
    await diagnostics.getByText("Routing verification is complete.",{exact:true}).waitFor();
    assert.equal(await diagnostics.getByText("GOKUL_DELIVERY_VALHALLA_URL",{exact:true}).count(),0,"verified setup hides configuration instructions");
    await diagnostics.locator("summary").click();
    for (const [state,label] of [["REVIEW_ONLY","Road-based checkout in review mode"],["PAUSED","Delivery checkout paused"],["BRANCH_CLOSED","Branch closed or inactive"],["EXPIRED","Published coverage expired"],["UNVERIFIED","Published coverage needs verification"],["NO_ENABLED_TIERS","No coverage tiers enabled"]]){
        coverageStatus=state;
        await coverage.getByRole("button",{name:"Refresh",exact:true}).click();
        await readiness.getByText(label,{exact:true}).waitFor();
        assert.equal(await readiness.getByText("Coverage published",{exact:true}).count(),0,"inactive coverage is not shown as active");
        assert.equal(await reviewAction.count(),0,"an already published version is never offered for repeat publication");
    }
    coverageStatus="ACTIVE";
    await coverage.getByRole("button",{name:"Refresh",exact:true}).click();
    await readiness.getByText("Coverage published",{exact:true}).waitFor();
    draftVersion="draft-5";
    await coverage.getByRole("button",{name:"Refresh",exact:true}).click();
    await readiness.getByText("New coverage draft ready",{exact:true}).waitFor();
    assert.equal(await reviewAction.isEnabled(),true,"new verified draft is still publishable");
    assert.equal(await readiness.getByText("Coverage published",{exact:true}).count(),1,"existing coverage stays active during review");
    draftVersion=publishedVersion;
    await coverage.getByRole("button",{name:"Refresh",exact:true}).click();
    await reviewAction.waitFor({state:"detached"});
    await page.screenshot({path:"/tmp/gokul-layouts/coverage-published-390.png",fullPage:true});
    await page.setViewportSize({width:320,height:800});
    assert.equal(await readiness.evaluate(node=>node.scrollWidth<=node.clientWidth),true,"coverage readiness must fit a narrow mobile viewport");
    await page.setViewportSize({width:390,height:900});
    const firstTier=coverage.locator("form").filter({hasText:"Core · up to 10 min"});
    const secondTier=coverage.locator("form").filter({hasText:"Extended · up to 20 min"});
    const fee=firstTier.getByLabel("Fee floor ₹",{exact:true});
    const minimum=firstTier.getByLabel("Minimum ₹",{exact:true});
    const saveTier=firstTier.getByRole("button",{name:"Save tier",exact:true});
    await fee.waitFor();
    await secondTier.getByLabel("Fee floor ₹",{exact:true}).fill("44");
    await coverage.getByLabel("Maximum ride (minutes)").fill("25");
    await fee.fill("37.5");
    await minimum.fill("100");
    await saveTier.click();
    await coverage.getByText("Tier settings saved.",{exact:true}).waitFor();
    assert.equal(await fee.inputValue(),"37.5","saved value must not reset while confirmation is pending");
    assert.equal(await saveTier.isDisabled(),true,"cannot overwrite with stale values");
    releaseTierReload();
    await page.waitForFunction(()=>!Array.from(document.querySelectorAll("button")).find(b=>b.textContent==="Save tier")?.disabled);
    assert.equal(await fee.inputValue(),"37.5");
    assert.equal(await minimum.inputValue(),"100");
    await coverage.getByRole("button",{name:"Refresh",exact:true}).click();
    await page.waitForFunction(()=>!Array.from(document.querySelectorAll("button")).find(b=>b.textContent==="Save tier")?.disabled);
    assert.equal(await fee.inputValue(),"37.5");
    assert.equal(tierFee,37.5);
    assert.equal(tierMinimum,100);
    assert.equal(await secondTier.getByLabel("Fee floor ₹",{exact:true}).inputValue(),"44","saving another tier preserves this draft");
    assert.equal(await secondTier.getByRole("button",{name:"Save tier",exact:true}).isDisabled(),true,"a draft from an earlier pricing revision cannot be saved");
    assert.equal(await coverage.getByLabel("Maximum ride (minutes)").inputValue(),"25","tier save preserves rollout draft");
    assert.equal(await coverage.getByRole("button",{name:"Save checkout mode",exact:true}).isDisabled(),true,"stale rollout draft must be reviewed again");
    page.once("dialog",dialog=>dialog.dismiss());
    await page.getByRole("button",{name:"Riders",exact:true}).click();
    assert.equal(await secondTier.getByLabel("Fee floor ₹",{exact:true}).inputValue(),"44");
    await secondTier.getByRole("button",{name:"Discard tier changes"}).click();
    assert.equal(await secondTier.getByLabel("Fee floor ₹",{exact:true}).inputValue(),"15");
    await coverage.getByRole("button",{name:"Discard checkout changes"}).click();
    await page.getByRole("button",{name:"New zone"}).click();
    await page.getByLabel("Locality",{exact:true}).fill("Unsaved locality");
    page.once("dialog",dialog=>dialog.dismiss());
    await page.getByRole("button",{name:"Riders",exact:true}).click();
    assert.equal(await page.getByLabel("Locality",{exact:true}).inputValue(),"Unsaved locality");
    page.once("dialog",dialog=>dialog.accept());
    await page.getByRole("button",{name:"Riders",exact:true}).click();
    await page.getByLabel("Locality",{exact:true}).waitFor({state:"hidden"});
    await page.screenshot({path:"/tmp/gokul-layouts/delivery-setup-390.png",fullPage:true});
    owner=true;
    mapUnavailable=true;
    await page.goto(base+"/admin/delivery-dispatch/setup");
    await page.getByLabel("Branch",{exact:true}).selectOption("2");
    await page.getByRole("button",{name:"Coverage & schedule"}).click();
    const policy=page.getByLabel("Delivery pricing policy");
    const reviewPrices=policy.getByRole("button",{name:"Review saved tier prices"});
    await reviewPrices.waitFor();
    await policy.getByLabel("Fee floor ₹",{exact:true}).first().waitFor();
    assert.equal(await policy.getByLabel("Fee floor ₹",{exact:true}).first().inputValue(),"37.5","pricing uses published settings even without a map");
    mapUnavailable=false;
    economicsDisabled=true; boundaryReady=false;
    await coverage.getByRole("button",{name:"Refresh",exact:true}).click();
    await policy.getByText("Delivery pricing is not ready. Enable the delivery economics feature before using road-based checkout.",{exact:true}).waitFor();
    assert.equal(await reviewPrices.isDisabled(),true);
    await readiness.getByText("Link published coverage or review a zone boundary",{exact:true}).waitFor();
    const operatingZone = coverage.getByLabel("Delivery geography and operating zone");
    await operatingZone.selectOption("22");
    assert.equal(await operatingZone.inputValue(),"22");
    await coverage.getByRole("button",{name:"Discard checkout changes"}).click();
    assert.equal(await operatingZone.inputValue(),"0");
    await readiness.getByRole("link",{name:"Review zone coverage map"}).waitFor();
    coverageStatus="REVIEW_ONLY";
    await coverage.getByRole("button",{name:"Refresh",exact:true}).click();
    await policy.getByText("Existing locality-based pricing is used at checkout.",{exact:true}).waitFor();
    assert.equal(await policy.getByRole("alert").count(),0);
    coverageStatus="ACTIVE"; economicsDisabled=false; boundaryReady=true;
    branchAccepting=false; productsReady=false; incompatiblePricingTiers=[1,2];
    await coverage.getByRole("button",{name:"Refresh",exact:true}).click();
    await readiness.getByText("Branch closed or checkout paused",{exact:true}).waitFor();
    await readiness.getByText("No eligible products available",{exact:true}).waitFor();
    await readiness.getByText("Tier fees exceed cap",{exact:true}).waitFor();
    await policy.getByText("Saved delivery fees exceed the strict fee cap for:",{exact:false}).waitFor();
    assert.equal(await readiness.getByText("Link published coverage or review a zone boundary",{exact:true}).count(),0);
    assert.equal(await readiness.getByText("Outside configured hours",{exact:true}).count(),0);
    assert.equal(await readiness.getByRole("link",{name:"Review zone coverage map"}).count(),0);
    branchAccepting=true; productsReady=true; incompatiblePricingTiers=[];
    await coverage.getByRole("button",{name:"Refresh",exact:true}).click();
    await reviewPrices.click();
    assert.equal(pricingWrites,0,"opening the review never approves pricing");
    await policy.getByText("Core · up to 10 min · Fee ₹37.5 · Minimum ₹100",{exact:true}).waitFor();
    await policy.getByText("Outer · up to 30 min · Fee ₹0 · Minimum ₹0 · Disabled",{exact:true}).waitFor();
    await policy.getByLabel("Fixed delivery fee for Core · up to 10 min",{exact:true}).fill("50");
    await policy.getByRole("button",{name:"Approve tier pricing"}).click();
    await policy.getByText("Published tier fees and minimums are used at checkout.",{exact:true}).waitFor();
    assert.equal(pricingWrites,1);
    owner=false;
    await page.goto(base+"/admin/delivery-dispatch/setup");
    await page.getByLabel("Branch",{exact:true}).selectOption("2");
    await page.getByRole("button",{name:"Coverage & schedule"}).click();
    const approvedTier=coverage.locator("form").filter({hasText:"Core · up to 10 min"});
    await approvedTier.getByLabel("Delivery fee ₹",{exact:true}).waitFor();
    assert.equal(await approvedTier.getByLabel("Delivery fee ₹",{exact:true}).isDisabled(),true);
    assert.equal(await approvedTier.getByLabel("Minimum ₹",{exact:true}).isDisabled(),true);
    await approvedTier.getByLabel("Open",{exact:true}).uncheck();
    await approvedTier.getByRole("button",{name:"Save tier",exact:true}).click();
    await coverage.getByText("Tier settings saved.",{exact:true}).waitFor();
    assert.equal(tierEnabled,false);
    assert.equal(tierFee,50);
    assert.equal(tierMinimum,100);
    owner=true;
    mapUnavailable=true;
    await page.goto(base+"/admin/delivery-dispatch/setup");
    await page.getByLabel("Branch",{exact:true}).selectOption("2");
    await page.getByRole("button",{name:"Coverage & schedule"}).click();
    const restore=policy.getByRole("button",{name:"Restore strict cost pricing"});
    await restore.waitFor();
    assert.equal(await restore.isDisabled(),true,"unready strict pricing cannot be restored");
    strictReady=true;
    await coverage.getByRole("button",{name:"Refresh",exact:true}).click();
    await restore.click();
    assert.equal(pricingWrites,1,"opening strict review never changes pricing");
    await policy.getByRole("button",{name:"Cancel review"}).click();
    await restore.click();
    await policy.getByRole("button",{name:"Confirm strict pricing"}).click();
    await policy.getByText("Strict cost policy is used at checkout.",{exact:true}).waitFor();
    assert.equal(pricingWrites,2);
    await page.goto(base+"/admin");
    await page.mouse.move(0,0); // Measure the normal state, not a hovered primary action.
    for(const label of ["Open order desk","Live dispatch"]){
        const action=page.getByRole("link",{name:label,exact:true});
        await action.waitFor();
        const colors=await action.evaluate(node=>({foreground:getComputedStyle(node).color,background:getComputedStyle(node).backgroundColor}));
        assert.equal(colors.foreground,"rgb(255, 255, 255)","primary link must use white text");
        assert.equal(colors.background,"rgb(20, 57, 54)","primary link must use dark teal");
    }

} finally {
    await browser.close();
}
