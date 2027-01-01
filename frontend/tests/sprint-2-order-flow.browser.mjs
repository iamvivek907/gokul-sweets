import {mkdir} from "node:fs/promises";
import assert from "node:assert/strict";
import {randomUUID} from "node:crypto";
import {createRequire} from "node:module";

const {chromium} = createRequire(import.meta.url)(process.env.PLAYWRIGHT_MODULE ?? "playwright");
const browser = await chromium.launch({headless: true});
const base = process.env.BROWSER_BASE ?? "http://127.0.0.1:3311";
const today = new Intl.DateTimeFormat("en-CA", {timeZone: "Asia/Kolkata"}).format(new Date());
// A real future business date keeps the selected-window test independent of CI start time.
const futureDeliveryDate = new Intl.DateTimeFormat("en-CA", {timeZone: "Asia/Kolkata"}).format(new Date(Date.now() + 86400000));
const branch = {id: 1, code: "MAIN", name: "Main branch", active: true, operational: true};
const alternate = {id: 2, code: "ALT", name: "Other branch", active: true, operational: true};
const product = {id: 101, name: "Kaju katli", price: 300, saleMode: "UNIT", available: true};
const headers = {
    "Access-Control-Allow-Origin": base,
    "Access-Control-Allow-Credentials": "true",
    "Access-Control-Allow-Methods": "GET, POST, PUT, OPTIONS",
    "Access-Control-Allow-Headers": "content-type, x-staff-csrf, idempotency-key",
    "Access-Control-Expose-Headers": "X-Staff-CSRF",
    "X-Staff-CSRF": "test-csrf"
};

try {
    const context = await browser.newContext({viewport: {width: 390, height: 900}, serviceWorkers: "block"});
    // The marker/confirmation tests need a loaded map, not network access to a live tile provider.
    let failTiles = false;
    let plannedDeliveryProduction = true;
    let testedTileFailure = false;
    await context.route("https://tile.openstreetmap.org/**", route => failTiles ? route.abort("failed") : route.fulfill({
        contentType: "image/svg+xml",
        body: '<svg xmlns="http://www.w3.org/2000/svg" width="256" height="256"><rect width="256" height="256" fill="#eee"/></svg>'
    }));
    await context.addInitScript(({branch, product}) => {
        Object.defineProperty(window, "BroadcastChannel", {value: undefined});
        window.initSendOTP = config => { window.__testDeliveryOtp = config; };
        if (!localStorage.getItem("gokul-selected-branch")) {
            localStorage.setItem("gokul-selected-branch", JSON.stringify(branch));
            localStorage.setItem("gokul-cart", JSON.stringify({branchId: branch.id, items: [{product, quantity: 1}]}));
        }
        Object.defineProperty(navigator, "geolocation", {
            value: {getCurrentPosition: (success, failure, options) => {
                window.__deliveryGpsOptions = options;
                if (window.__deliveryTestGps === "hold") {
                    const finish = (latitude = 26.85, longitude = 80.94) => success({coords: {latitude, longitude, accuracy: 180}});
                    (window.__heldDeliveryTestGps ??= []).push({finish, fail: () => failure({code: 1})});
                    window.__finishDeliveryTestGps = finish;
                } else if (window.__deliveryTestGps === "previous") {
                    success({coords: {latitude: 26.84, longitude: 80.93, accuracy: 15}});
                } else if (window.__deliveryTestGps) success({coords: {latitude: 26.85, longitude: 80.94, accuracy: 180}});
                else failure({code: 1});
            }}
        });
    }, {branch, product});
    let signedIn = true;
    let modernDelivery = false;
    let locationCovered = true;
    let locationPaused = false;
    let pinUnreachable = false;
    let transitLimited = false;
    let locationChecks = 0;
    let locationThrottleResponses = 0;
    let locationServiceUnavailable = false;
    let quoteThrottleResponses = 0;
    let quoteConnectionFailures = 0;
    let heldLocationCheck;
    let holdPrimaryLocation;
    let alternateLocationStarted;
    let otpExchanges = 0;
    let deferLocationMenu = false;
    let lastLocationRequest;
    let onlyAlternateCovered = false;
    let scheduledOnlyBranch;
    let acceptedPriceRequests = 0;
    let privateIdentityReads = 0;
    let rejectDeliveryPrice = false;
    let changedDeliveryPrice = false;
    let nextAsapWindow = false;
    let customerSignedIn = true;
    let customerPhone = "+919876543210";
    let allWindowsHeld = false;
    let accepted = false;
    let key;
    let decisions = 0;
    let retainedPin = {};
    let rejectSavedPin = false;
    let rejectedPinWrites = 0;
    let expectedQuoteLatitude = 26.85;
    let newSavedAddress;
    let heldAddressSave;
    let newPinWrites = 0;
    let newAddressPosts = 0;
    let rejectNewPin = false;
    let switchAccountOnSavedPin = false;
    let quotes = 0;
    let reservationCount = 0;
    let abandoned = 0;
    let releaseKey;
    let staleAttemptKey;
    let paused = true;
    let resumeAttempts = 0;
    const oldPause = "1a6e785d-a021-499e-b372-43c4418b0dfe";
    const newPause = "d63891cc-a434-439c-8283-11bc2446e02a";
    const laterPause = "7609c717-ad48-4b58-818d-df75d5fc4f9b";
    let pauseToken = oldPause;
    let replayAttemptKey;
    let replayReleaseKey;
    let testExpiredRetry = false;
    let testReloadRecovery = false;
    let recoveryLookups = 0;
    let retireCalls = 0;
    let heldAreaQuote;
    let releaseMenuPreview;
    let heldMenuPreview;
    function delayNextAreaQuote(staleResponse = true) {
        let finish;
        const gate = new Promise(resolve => {finish = resolve;});
        heldAreaQuote = {gate, staleResponse};
        return finish;
    }
    let heldIdentityResponses;
    let heldAddressResponses;
    let failNextPrivateIdentity = false;
    let failPrivateIdentity = false;
    function delayIdentityResponses(addressesOnly = false) {
        let finish;
        const gate = new Promise(resolve => {finish = resolve;});
        if (addressesOnly) heldAddressResponses = gate;
        else heldIdentityResponses = gate;
        return () => {
            if (addressesOnly) heldAddressResponses = undefined;
            else heldIdentityResponses = undefined;
            finish();
        };
    }
    let releaseReservation;
    const reservationGate = new Promise(resolve => {releaseReservation = resolve;});
    const decision = () => ({
        orderNumber: "GOKUL-PAID-TEST",
        state: accepted ? "ACCEPTED" : "PENDING",
        deadline: new Date(Date.now() + 120000).toISOString(),
        stage: 0,
        handler: accepted ? "Duty lead one" : null
    });
    await context.route("**/api/**", async route => {
        const request = route.request();
        const url = new URL(request.url());
        const path = url.pathname;
        if (request.method() === "OPTIONS") return route.fulfill({status: 204, headers});
        let json = [];
        if (path === "/api/storefront/features") json = {
            today, futureOrderingDays: 30, plannedDeliveryProduction, futuristicStorefrontV2: modernDelivery, deliveryLocalityCheck: true, deliveryCheckout: true,
            deliveryZones: true, deliveryAddressBoundaries: true, deliveryCapacity: true, adminPreparationBoard: true, customerAccountHub: true, pickupAddOns: modernDelivery
        };
        else if (path === "/api/branches") json = [branch, alternate];
        else if (path === "/api/branches/1") json = branch;
        else if (path === "/api/branches/2") json = alternate;
        else if (modernDelivery && path === "/api/menu") json = [{id:1,name:"Sweets",products:[{...product,categoryId:1,categoryName:"Sweets",imageUrl:null}]}];
        else if (path === "/api/storefront/customer-identity") json = {enabled: true, guestCheckoutEnabled: otpExchanges > 0};
        else if (path === "/api/customer/identity/start") json = {};
        else if (path === "/api/customer/identity/exchange") { customerSignedIn=true; otpExchanges++; json={authenticated:true}; }
        else if (path === "/api/customer/identity/me") {
            if (url.searchParams.get("includeAddresses") === "true") {
                privateIdentityReads++;
                if (failNextPrivateIdentity) {
                    failNextPrivateIdentity = false;
                    return route.fulfill({status: 503, headers, json: {message: "Temporary identity outage"}});
                }
                if (failPrivateIdentity) return route.abort("failed");
            }
            await heldIdentityResponses;
            if (url.searchParams.get("includeAddresses") === "true") await heldAddressResponses;
            json = customerSignedIn
                ? {authenticated: true, name: "Test Customer", phone: customerPhone, checkoutScope: "scope:" + customerPhone} : {authenticated: false};
            if (customerSignedIn && url.searchParams.get("includeAddresses") === "true")
                json.addresses = customerPhone.endsWith("0001")
                    ? [{id: 11, label: "Other home", addressLine: "House 11 Main Road", locality: "Other locality", postalCode: "226001"}]
                    : [{id: 10, label: "Home", addressLine: "House 10 Main Road", locality: "Main Road", postalCode: "226001", ...retainedPin},
                        ...(newSavedAddress ? [newSavedAddress] : [])];
        } else if (path === "/api/customer/identity/account/addresses" && request.method() === "POST") {
            const {expectedCheckoutScope, ...input} = request.postDataJSON();
            assert.equal(expectedCheckoutScope, "scope:" + customerPhone);
            newAddressPosts++;
            await heldAddressSave;
            newSavedAddress = {id: 12, ...input};
            json = newSavedAddress;
        } else if (path.endsWith("/account/addresses/12/pin")) {
            assert.equal(request.method(), "PUT");
            const {latitude, longitude, expectedCheckoutScope, ...details} = request.postDataJSON();
            assert.equal(expectedCheckoutScope, "scope:" + customerPhone);
            assert.deepEqual(details, {addressLine: newSavedAddress.addressLine, locality: newSavedAddress.locality, postalCode: newSavedAddress.postalCode});
            assert.deepEqual({latitude, longitude}, {latitude: 26.85, longitude: 80.94});
            if (rejectNewPin) return route.fulfill({status: 503, headers, json: {}});
            newSavedAddress = {...newSavedAddress, latitude, longitude};
            newPinWrites++;
            return route.fulfill({status: 204, headers});
        } else if (path.endsWith("/account/addresses/10/pin")) {
            assert.equal(request.method(), "PUT");
            assert.deepEqual(request.postDataJSON(), {
                latitude: 26.85, longitude: 80.94, addressLine: "House 10 Main Road", locality: "Main Road", postalCode: "226001",
                expectedCheckoutScope: "scope:" + customerPhone
            });
            if (switchAccountOnSavedPin) {
                switchAccountOnSavedPin = false;
                customerPhone = "+919000000001";
                return route.fulfill({status: 409, headers, json: {message: "Your account changed. Review your delivery address again."}});
            }
            if (rejectSavedPin) {
                rejectedPinWrites++;
                return route.fulfill({status: 503, headers, json: {}});
            }
            retainedPin = {latitude: 26.85, longitude: 80.94};
            return route.fulfill({status: 204, headers});
        }
        else if (path === "/api/admin/auth/me") {
            if (!signedIn) return route.fulfill({status: 401, headers, json: {}});
            json = {staffId: 7, fullName: "Duty lead one", username: "lead", roleName: "MANAGER", branchIds: [1, 2],
                permissions: ["ORDER_VIEW", "ORDER_START_PREPARATION", "ORDER_CANCEL"]};
        } else if (path === "/api/admin/order-acceptance") {
            json = url.searchParams.get("branchId") === "1" ? [decision()] : [];
        } else if (path === "/api/admin/order-acceptance/branches/1") {
            json = {available: false, paused, pauseToken: paused ? pauseToken : null, policy: null, roster: []};
        } else if (path === "/api/admin/order-acceptance/branches/1/resume") {
            assert.equal(request.method(), "POST");
            assert.equal(request.headers()["x-staff-csrf"], "test-csrf");
            if (++resumeAttempts === 1) {
                assert.equal(url.searchParams.get("pauseToken"), oldPause);
                pauseToken = newPause;
                return route.fulfill({status: 409, headers, json: {}});
            }
            assert.equal(url.searchParams.get("pauseToken"), laterPause);
            paused = false;
            return route.fulfill({status: 204, headers});
        } else if (path.endsWith("/GOKUL-PAID-TEST/decision")) {
            decisions++;
            const sentKey = request.headers()["idempotency-key"];
            assert.ok(sentKey);
            assert.equal(request.headers()["x-staff-csrf"], "test-csrf");
            assert.equal(request.postDataJSON().action, "ACCEPT");
            if (decisions === 1) {
                key = sentKey;
                return route.abort("failed");
            }
            assert.equal(sentKey, key);
            accepted = true;
            json = decision();
        } else if (path === "/api/storefront/delivery/location-check") {
            locationChecks++;
            const locationRequest=request.postDataJSON();
            lastLocationRequest=locationRequest;
            if (locationServiceUnavailable) return route.fulfill({status:503,headers,json:{}});
            if (locationThrottleResponses > 0) {
                locationThrottleResponses--;
                return route.fulfill({status:429,headers:{...headers,"Retry-After":"1","Access-Control-Expose-Headers":"X-Staff-CSRF, Retry-After"},json:{}});
            }
            await heldLocationCheck;
            if (locationRequest.branchId===branch.id) await holdPrimaryLocation;
            if (locationRequest.branchId===alternate.id) alternateLocationStarted?.();
            const covered=locationCovered&&(!onlyAlternateCovered||locationRequest.branchId===alternate.id);
            const timeOpen=locationRequest.preferredArrival!=="03:00" && (!scheduledOnlyBranch || !locationRequest.preferredArrival || locationRequest.branchId===scheduledOnlyBranch);
            json = {covered,availableNow:covered&&timeOpen&&!deferLocationMenu&&!locationPaused,menuCheckRequired:covered&&timeOpen&&deferLocationMenu&&!locationPaused,reason:transitLimited?"TRANSIT_LIMIT":pinUnreachable?"PIN_UNREACHABLE":locationPaused?"PAUSED":undefined};
        } else if (path === "/api/storefront/delivery/menu-preview") {
            await heldMenuPreview;
            json = {availableProductIds: request.postDataJSON().items.map(item=>item.productId)};
        } else if (path === "/api/storefront/delivery/quote") {
            quotes++;
            if (quoteConnectionFailures > 0) {
                quoteConnectionFailures--;
                return route.abort("failed");
            }
            if (quoteThrottleResponses > 0) {
                quoteThrottleResponses--;
                return route.fulfill({status:503,headers:{...headers,"Retry-After":"1","Access-Control-Expose-Headers":"X-Staff-CSRF, Retry-After"},json:{}});
            }
            if (heldAreaQuote) {
                const {gate, staleResponse} = heldAreaQuote;
                heldAreaQuote = undefined;
                await gate;
                if (staleResponse)
                    return route.fulfill({headers, json: {provisionalWindows: [], orderable: false, notice: "Stale area response"}});
            }
            assert.equal(request.postDataJSON().branchId, 1);
            assert.equal(request.postDataJSON().postalCode, "226001");
            assert.equal(request.postDataJSON().latitude, expectedQuoteLatitude);
            const requestedDate = request.postDataJSON().serviceDate;
            const window = expectedQuoteLatitude === 26.84
                ? {id: 4, serviceDate: requestedDate, startsAt: "17:00", endsAt: "18:00"}
                : {id: 5, serviceDate: requestedDate, startsAt: "18:00", endsAt: "19:00"};
            if (modernDelivery) window.earliestArrivalAt = requestedDate + "T18:20:00";
            if (modernDelivery && nextAsapWindow && !request.postDataJSON().preferredArrival) {
                Object.assign(window,{id:6,startsAt:"19:00",endsAt:"20:00",earliestArrivalAt:requestedDate+"T19:20:00"});
            }
            json = allWindowsHeld ? {provisionalWindows: [], orderable: false, notice: "No delivery windows are currently available."}
                : quotes === 1
                ? {provisionalWindows: [], orderable: false, notice: "These products are not offered for delivery in this area.",
                    unavailableProductIds: [product.id]}
                : {provisionalWindows: [window],
                    orderable: false, notice: "Provisional delivery window", ...(modernDelivery ? {road:{branchName:"Main branch",minimum:rejectDeliveryPrice?500:0,fee:10},paymentDeadlines:{[window.id]:requestedDate+(nextAsapWindow?"T19:50:00":"T18:50:00")},priceEstimate:rejectDeliveryPrice?null:{subtotal:changedDeliveryPrice?320:300,deliveryFee:30},priceStatus:rejectDeliveryPrice?"MINIMUM_NOT_MET":"AVAILABLE"} : {})};
        } else if (path === "/api/storefront/delivery/accepted-quote") {
            acceptedPriceRequests++;
            json = {windowId: request.postDataJSON().windowId, serviceDate: request.postDataJSON().quote.serviceDate, startsAt: modernDelivery && nextAsapWindow ? "19:00" : "18:00", endsAt: modernDelivery ? nextAsapWindow ? "20:00" : request.postDataJSON().quote.preferredArrival ? "18:40" : "19:00" : "19:00",
                items: [{productId:product.id, productName: product.name, subtotal:changedDeliveryPrice?"320.00":"300.00",
                    totalAmount: changedDeliveryPrice?"320.00":"300.00"}], currency: "INR",
                subtotal: changedDeliveryPrice?"320.00":"300.00", taxAmount: "0.00", deliveryFee: "30.00", totalAmount: changedDeliveryPrice?"350.00":"330.00",
                ...(modernDelivery ? {earliestArrivalAt:request.postDataJSON().quote.serviceDate+(nextAsapWindow?"T19:25:00":"T18:25:00")} : {}),
                expiresAt: new Date(await page.evaluate(()=>Date.now()) + 600000).toISOString(), token: "test-quote",
                attempt: {idempotencyKey: randomUUID(), releaseKey: randomUUID(), proof: "server-issued-test-proof"}};
        } else if (path === "/api/storefront/delivery/orders/retire") {
            assert.equal(request.headers()["idempotency-key"], staleAttemptKey);
            assert.equal(request.postDataJSON().reservationReleaseKey, releaseKey);
            assert.equal(request.postDataJSON().attemptProof, "server-issued-test-proof");
            retireCalls++;
            allWindowsHeld = false;
            return route.fulfill({status: 204, headers});
        } else if (path === "/api/storefront/delivery/orders/recover") {
            assert.equal(request.headers()["idempotency-key"], replayAttemptKey);
            assert.equal(request.postDataJSON().reservationReleaseKey, replayReleaseKey);
            if (++recoveryLookups === 1) return route.fulfill({status: 403, headers, json: {}});
            if (recoveryLookups === 2) return route.fulfill({status: 204, headers});
            json = {id: 904, orderNumber: "RECOVERED-DELIVERY-ORDER", branchId: 1, windowId: 5,
                orderStatus: "PENDING_PAYMENT", totalAmount: 330, reservationExpired: true, paymentStatus: "PENDING",
                reservationExpiresAt: new Date(Date.now() - 60000).toISOString(), createdAt: new Date().toISOString()};
        } else if (path === "/api/storefront/delivery/orders" && testReloadRecovery) {
            replayAttemptKey = request.headers()["idempotency-key"];
            replayReleaseKey = request.postDataJSON().reservationReleaseKey;
            return route.abort("failed");
        } else if (path === "/api/storefront/delivery/orders" && testExpiredRetry) {
            const checkoutKey = request.headers()["idempotency-key"];
            const checkoutReleaseKey = request.postDataJSON().reservationReleaseKey;
            if (!replayAttemptKey) {
                replayAttemptKey = checkoutKey;
                replayReleaseKey = checkoutReleaseKey;
                return route.abort("failed");
            }
            assert.equal(checkoutKey, replayAttemptKey);
            assert.equal(checkoutReleaseKey, replayReleaseKey);
            json = {id: 903, orderNumber: "EXPIRED-DELIVERY-ORDER", branchId: 1, windowId: 5,
                orderStatus: "CANCELLED", totalAmount: 330, reservationExpired: true,
                reservationExpiresAt: new Date(Date.now() - 60000).toISOString(), createdAt: new Date().toISOString()};
        } else if (path === "/api/storefront/delivery/orders") {
            reservationCount++;
            staleAttemptKey = request.headers()["idempotency-key"];
            releaseKey = request.postDataJSON().reservationReleaseKey;
            assert.match(releaseKey, /^[0-9a-f-]{36}$/);
            assert.notEqual(releaseKey, request.headers()["idempotency-key"]);
            await reservationGate;
            json = {id: 902, orderNumber: "STALE-DELIVERY-ORDER", branchId: 1, windowId: 5,
                orderStatus: "PENDING_PAYMENT", totalAmount: 330,
                reservationExpiresAt: new Date(Date.now() + 600000).toISOString(),
                createdAt: new Date().toISOString()};
        } else if (path === "/api/storefront/delivery/orders/STALE-DELIVERY-ORDER/abandon") {
            assert.equal(request.method(), "POST");
            assert.equal(customerSignedIn, false);
            assert.equal(request.postDataJSON().reservationReleaseKey, releaseKey);
            abandoned++;
            reservationCount--;
            return route.fulfill({status: 204, headers});
        } else if (path === "/api/admin/orders/queue") json = {orders: [], returnedCount: 0, limit: 50, hasMore: false};
        else if (path === "/api/admin/orders/planning") json = {orders: [], slots: [], counts: {}, page: 0, total: 0};
        else if (path === "/api/admin/orders/queue/counts") json = {eligible: 0, preparing: 0, ready: 0, actionableTotal: 0};
        return route.fulfill({headers, json});
    });
    const page = await context.newPage();
    page.setDefaultTimeout(12000);
    const locationSelected = page.getByText("Delivery location selected.", {exact: true});
    const confirmPin = page.getByRole("button", {name: "Confirm delivery location", exact: true});
    const mapPin = page.getByLabel("Delivery location map").getByTitle("Delivery pin", {exact: true});
    async function confirmCurrentPin() {
        await mapPin.waitFor();
        await confirmPin.click();
    }
    async function chooseLocation() {
        await page.evaluate(() => { window.__deliveryTestGps = true; });
        await page.getByRole("button", {name: "Use my location", exact: true}).click();
        await page.getByText("Delivery pin placed. Confirm its position.", {exact: true}).waitFor();
        await page.getByText(/GPS accuracy: approximately 180 m/).waitFor();
        assert.equal(await page.evaluate(() => window.__deliveryGpsOptions.enableHighAccuracy), true);
        assert.equal(await page.evaluate(() => window.__deliveryGpsOptions.maximumAge), 0);
        if (!testedTileFailure) {
            const centre = page.getByRole("button", {name:"Use map centre",exact:true});
            await centre.waitFor();
            await page.waitForFunction(() => [...document.querySelectorAll("button")].some(b=>b.textContent==="Use map centre"&&!b.disabled));
            failTiles=true;
            await page.locator(".leaflet-control-zoom-in").click();
            await page.getByText(/Map imagery is unavailable/).waitFor();
            assert.equal(await centre.isEnabled(),false);
            assert.equal(await confirmPin.isEnabled(),false,"an inaccurate GPS pin cannot be confirmed without street imagery");
            await page.getByLabel("Delivery location map").click({position:{x:100,y:100}});
            assert.equal(await page.getByText(/GPS accuracy: approximately 180 m/).isVisible(),true);
            failTiles=false;
            const mapBounds = await page.getByLabel("Delivery location map").boundingBox();
            await page.mouse.move(mapBounds.x+mapBounds.width/2,mapBounds.y+mapBounds.height/2);
            await page.mouse.down();
            await page.mouse.move(mapBounds.x+mapBounds.width/2+180,mapBounds.y+mapBounds.height/2,{steps:12});
            await page.mouse.up();
            await page.waitForTimeout(700);
            assert.equal(await centre.isEnabled(),false,"partial recovery must not unlock retained failed map tiles");
            await page.getByRole("button",{name:"Retry map",exact:true}).click();
            await page.waitForFunction(() => [...document.querySelectorAll("button")].some(b=>b.textContent==="Use map centre"&&!b.disabled));
            // Re-select a point and obtain the original GPS fix again. This re-centres
            // deterministically, unlike reversing a drag after Leaflet's inertial panning.
            await centre.click();
            await page.getByRole("button",{name:"Use my location",exact:true}).click();
            await page.getByText(/GPS accuracy: approximately 180 m/).waitFor();
            await page.waitForFunction(() => [...document.querySelectorAll("button")].some(b=>b.textContent==="Confirm delivery location"&&!b.disabled));
            testedTileFailure=true;
        }
        if (new URL(page.url()).searchParams.get("location") !== "1") await confirmCurrentPin();
    }
    failPrivateIdentity = true;
    await page.goto(`${base}/delivery/check?location=1`);
    await page.getByRole("button", {name: "Retry account check"}).waitFor();
    assert.equal(await page.getByLabel("Use a saved address").count(), 0);
    assert.equal(newAddressPosts, 0);
    failPrivateIdentity = false;
    await page.getByRole("button", {name: "Retry account check"}).click();
    await page.getByLabel("Use a saved address").waitFor();
    await page.goto(`${base}/delivery/check`);
    await page.getByLabel("Use a saved address").selectOption("10");
    assert.equal(await page.getByLabel("Locality or neighbourhood").inputValue(), "Main Road");
    await page.getByRole("button", {name: "Use my location"}).click();
    await page.getByText(/Location is unavailable or permission was declined/).waitFor();
    await page.getByLabel("Delivery date (IST)").fill(today);
    await chooseLocation();
    await page.getByRole("button", {name: "Check area"}).click();
    await page.getByText("Unavailable for delivery", {exact: true}).waitFor();
    await page.getByText("Kaju katli", {exact: true}).waitFor();
    assert.equal(quotes, 1);
    await page.getByLabel("Locality or neighbourhood").fill("Main Road East");
    await page.getByText("Unavailable for delivery", {exact: true}).waitFor({state: "hidden"});
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true);

    // A newly verified account must repopulate checkout without losing a manually entered address.
    customerSignedIn = false;
    await page.goto(`${base}/delivery/check?manual=1`);
    await page.getByRole("button", {name: "Enter address details"}).click();
    if (!await page.locator("#delivery-locality").isVisible()) {
        await page.getByRole("button", {name: "Enter address details"}).click();
    }
    await page.locator("#delivery-locality").fill("Main Road");
    assert.equal(await page.locator("#delivery-locality").inputValue(), "Main Road");
    await page.locator("#delivery-postal-code").fill("226001");
    assert.equal(await page.getByLabel("Locality or neighbourhood").inputValue(), "Main Road");
    assert.equal(await page.getByLabel("Six-digit PIN code").inputValue(), "226001");
    await page.getByLabel("Delivery date (IST)").fill(today);
    assert.equal(await page.getByLabel("Locality or neighbourhood").inputValue(), "Main Road");
    await chooseLocation();
    await page.getByRole("button", {name: "Check area"}).click();
    const review = page.getByRole("button", {name: "Review delivery price"});
    await review.waitFor();
    assert.equal(await review.isDisabled(), true);
    await page.getByLabel("Full delivery address").fill("House 20 Main Road");
    customerSignedIn = true;
    await page.evaluate(() => window.dispatchEvent(new Event("gokul-customer-identity-changed")));
    await page.waitForFunction(() => document.querySelector("#delivery-name")?.value === "Test Customer");
    assert.equal(await review.isEnabled(), true);
    assert.equal(await page.getByLabel("Full delivery address").inputValue(), "House 20 Main Road");
    assert.equal(await page.getByLabel("Your name").inputValue(), "Test Customer");

    await page.locator('input[name="delivery-window"]').check();
    await review.click();
    await Promise.all([
        page.waitForRequest(request => new URL(request.url()).pathname === "/api/storefront/delivery/orders"
            && request.method() === "POST"),
        page.getByRole("button", {name: "Confirm delivery and continue to payment"}).click()
    ]);
    customerSignedIn = false;
    await page.evaluate(() => window.dispatchEvent(new Event("gokul-customer-identity-changed")));
    await locationSelected.waitFor({state: "hidden"});
    const finished = page.waitForResponse(response => new URL(response.url()).pathname === "/api/storefront/delivery/orders"
        && response.request().method() === "POST");
    const abandonedResponse = page.waitForResponse(response => new URL(response.url()).pathname
        === "/api/storefront/delivery/orders/STALE-DELIVERY-ORDER/abandon"
        && response.request().method() === "POST");
    releaseReservation();
    await (await finished).finished();
    assert.equal((await abandonedResponse).status(), 204);
    assert.equal(await review.count(), 0);
    assert.equal(await page.locator("#delivery-locality").inputValue(), "");
    assert.equal(await page.locator("#delivery-postal-code").inputValue(), "");
    assert.equal(reservationCount, 0);
    assert.equal(abandoned, 1);
    assert.match(page.url(), /\/delivery\/check/);
    assert.equal(await page.evaluate(() => localStorage.getItem("gokul-pending-order")), null);
    assert.doesNotMatch(await page.evaluate(() => localStorage.getItem("gokul-order-history") ?? ""), /STALE-DELIVERY-ORDER/);

    customerSignedIn = true;
    testExpiredRetry = true;
    await page.evaluate(() => window.dispatchEvent(new Event("gokul-customer-identity-changed")));
    if (!await page.locator("#delivery-locality").isVisible()) {
        await page.getByRole("button", {name: "Enter address details"}).click();
    }
    await page.locator("#delivery-locality").fill("Main Road");
    await page.locator("#delivery-postal-code").fill("226001");
    await chooseLocation();
    allWindowsHeld = true;
    const checkArea = page.getByRole("button", {name: "Check area"});
    const noWindows = page.getByText("No delivery windows are currently available.", {exact: true});
    await checkArea.click();
    await noWindows.waitFor();
    const finishReleasedAreaQuote = delayNextAreaQuote();
    const startedAreaCheck = page.waitForRequest(request => new URL(request.url()).pathname === "/api/storefront/delivery/quote" && request.method() === "POST");
    await checkArea.click();
    await startedAreaCheck;
    const quotesBeforeRelease = quotes;
    const releasePrevious = page.getByRole("button", {name: "Release previous delivery reservation"});
    await releasePrevious.click();
    await page.getByText("Previous delivery attempt released. Review the delivery price to continue.", {exact: true}).waitFor();
    await review.and(page.locator("button:enabled")).waitFor();
    finishReleasedAreaQuote();
    assert.equal(retireCalls, 1);
    assert.equal(quotes, quotesBeforeRelease + 1);
    await noWindows.waitFor({state: "hidden"});
    assert.equal(await page.getByText("Stale area response", {exact: true}).count(), 0);
    await page.getByLabel("Full delivery address").fill("House 20 Main Road");
    await page.locator('input[name="delivery-window"]').check();
    await review.click();
    const reserve = page.getByRole("button", {name: "Confirm delivery and continue to payment"});
    await reserve.click();
    await page.getByText("Unable to connect to the restaurant server.", {exact: true}).waitFor();
    const address = page.getByLabel("Full delivery address");
    await address.fill("House 21 Main Road");
    assert.equal(await review.isDisabled(),true,"legacy street edits require explicit pin reconfirmation");
    await page.getByRole("button",{name:"Review map pin",exact:true}).click();
    await confirmCurrentPin();
    await review.click();
    await reserve.click();
    await page.getByText("Check or release the previous delivery reservation before changing these details.", {exact: true}).waitFor();
    await address.fill("House 20 Main Road");
    assert.equal(await review.isDisabled(),true,"legacy street edits require explicit pin reconfirmation");
    await page.getByRole("button",{name:"Review map pin",exact:true}).click();
    await confirmCurrentPin();
    await review.click();
    await reserve.click();
    await page.getByText("That delivery reservation is closed. Review the delivery price to continue.").waitFor();
    await review.and(page.locator("button:enabled")).waitFor();
    assert.match(page.url(), /\/delivery\/check/);
    assert.equal(await page.evaluate(() => localStorage.getItem("gokul-pending-order")), null);
    assert.doesNotMatch(await page.evaluate(() => localStorage.getItem("gokul-order-history") ?? ""), /EXPIRED-DELIVERY-ORDER/);

    testReloadRecovery = true;
    const expiredKey = replayAttemptKey;
    await page.locator('input[name="delivery-window"]').check();
    await review.click();
    await reserve.click();
    await page.getByText("Unable to connect to the restaurant server.", {exact: true}).waitFor();
    assert.notEqual(replayAttemptKey, expiredKey);
    const recover = page.getByRole("button", {name: "Check previous delivery reservation"});
    allWindowsHeld = true;
    await page.getByRole("button", {name: "Check area"}).click();
    await page.getByText("No delivery windows are currently available.", {exact: true}).waitFor();
    assert.equal(await page.getByRole("heading", {name: "Choose a window, then review the price."}).count(), 0);
    await recover.click();
    const previousReservation = page.getByRole("region", {name: "Previous delivery reservation"});
    await previousReservation.getByText("Verify the original phone number to recover your delivery reservation.", {exact: true}).waitFor();

    const finishOldAccountQuote = delayNextAreaQuote();
    const oldAccountQuoteStarted = page.waitForRequest(request => new URL(request.url()).pathname === "/api/storefront/delivery/quote" && request.method() === "POST");
    await checkArea.click();
    await oldAccountQuoteStarted;
    const quotesBeforeSwitch = quotes;
    const otherAccount = page.waitForResponse(response =>
        new URL(response.url()).pathname === "/api/customer/identity/me"
        && response.request().method() === "GET");
    customerPhone = "+919000000001";
    await page.evaluate(() => window.dispatchEvent(new Event("gokul-customer-identity-changed")));
    await (await otherAccount).finished();
    await recover.waitFor({state: "hidden"});
    await page.getByRole("button", {name: "Enter address details"}).waitFor();
    finishOldAccountQuote();
    assert.equal(quotes, quotesBeforeSwitch);
    assert.equal(await review.count(), 0);
    assert.equal(await locationSelected.count(), 0);
    assert.equal(await page.locator("#delivery-locality").inputValue(), "");
    assert.equal(await page.locator("#delivery-postal-code").inputValue(), "");
    assert.equal(await page.getByText("Stale area response", {exact: true}).count(), 0);
    const persisted = await page.evaluate(() => [JSON.stringify(localStorage), JSON.stringify(sessionStorage)]);
    for (const storage of persisted) assert.doesNotMatch(storage, /26\.85|80\.94|House 20 Main Road/);
    allWindowsHeld = false;
    if (!await page.locator("#delivery-locality").isVisible()) {
        await page.getByRole("button", {name: "Enter address details"}).click();
    }
    await page.locator("#delivery-locality").fill("Other account area");
    await page.locator("#delivery-postal-code").fill("226001");
    await chooseLocation();
    await checkArea.click();
    await review.and(page.locator("button:enabled")).waitFor();
    await page.waitForFunction(() => document.querySelector("#delivery-phone")?.value.includes("9000000001"));
    customerPhone = "+919876543210";
    await page.evaluate(() => window.dispatchEvent(new Event("gokul-customer-identity-changed")));
    await recover.and(page.locator("button:enabled")).waitFor();
    await page.reload();
    await recover.and(page.locator("button:enabled")).waitFor();
    await recover.click();
    await previousReservation.getByText("We could not find the reservation yet.", {exact: false}).waitFor();
    await recover.click();
    await page.waitForURL("**/checkout/payment/RECOVERED-DELIVERY-ORDER");
    assert.equal(recoveryLookups, 3);

    await page.evaluate(() => {
        sessionStorage.setItem("gokul-delivery-checkout-attempts", JSON.stringify([{
            idempotencyKey: crypto.randomUUID(), releaseKey: crypto.randomUUID(), proof: "guest-attempt",
            accountScope: "guest", cartFingerprint: "test-cart", draftDigest: "0".repeat(64)
        }]));
    });
    failNextPrivateIdentity = true;
    const finishInitialIdentity = delayIdentityResponses();
    const firstIdentityFailure = page.waitForResponse(r => new URL(r.url()).pathname === "/api/customer/identity/me"
        && new URL(r.url()).searchParams.get("includeAddresses") === "true" && r.status() === 503);
    const finishInitialQuote = delayNextAreaQuote(false);
    await page.goto(`${base}/delivery/check?restore=1`);
    await firstIdentityFailure;
    await recover.waitFor();
    // Release the retry before interactive map steps: its production timeout must not
    // depend on how long a loaded CI worker takes to fill and confirm the address.
    await Promise.all([
        page.waitForResponse(r => new URL(r.url()).pathname === "/api/customer/identity/me"
            && new URL(r.url()).searchParams.get("includeAddresses") === "true" && r.status() === 200),
        Promise.resolve().then(finishInitialIdentity)
    ]);
    await recover.waitFor({state: "hidden"});
    if (!await page.locator("#delivery-locality").isVisible()) {
        await page.getByRole("button", {name: "Enter address details"}).click();
    }
    await page.locator("#delivery-locality").fill("Main Road");
    await page.locator("#delivery-postal-code").fill("226001");
    await page.locator("#delivery-service-date").fill(today);
    await chooseLocation();
    await Promise.all([
        page.waitForRequest(r => new URL(r.url()).pathname === "/api/storefront/delivery/quote" && r.method() === "POST"),
        checkArea.click()
    ]);
    finishInitialQuote();
    await review.and(page.locator("button:enabled")).waitFor();
    await page.getByLabel("Full delivery address").fill("House 20 Main Road");
    await page.evaluate(() => sessionStorage.removeItem("gokul-delivery-checkout-attempts"));

    const savedAddress = page.getByLabel("Use a saved address");
    await savedAddress.waitFor();
    const privateSessionRequest = request => {
        const url = new URL(request.url());
        return url.pathname === "/api/customer/identity/me" && url.searchParams.get("includeAddresses") === "true";
    };
    const setVisibility = state => page.evaluate(value => {
        Object.defineProperty(document, "visibilityState", {configurable: true, value});
        document.dispatchEvent(new Event("visibilitychange"));
    }, state);

    // Returning to the same account preserves a public check already underway.
    const finishForegroundQuote = delayNextAreaQuote(false);
    await Promise.all([
        page.waitForRequest(r => new URL(r.url()).pathname === "/api/storefront/delivery/quote" && r.method() === "POST"),
        checkArea.click()
    ]);
    const quotesBeforeForeground = quotes;
    await setVisibility("hidden");
    assert.equal(await locationSelected.count(), 0);
    assert.equal(await savedAddress.count(), 0);
    const finishForegroundIdentity = delayIdentityResponses();
    const foregroundIdentity = page.waitForRequest(privateSessionRequest);
    await setVisibility("visible");
    await foregroundIdentity;
    await Promise.all([
        page.waitForResponse(r => new URL(r.url()).pathname === "/api/storefront/delivery/quote" && r.request().method() === "POST"),
        Promise.resolve().then(finishForegroundQuote)
    ]);
    assert.equal(await review.count(), 0);
    finishForegroundIdentity();
    await review.and(page.locator("button:enabled")).waitFor();
    await savedAddress.waitFor();
    assert.equal(quotes, quotesBeforeForeground);
    assert.equal(await locationSelected.count(), 1);
    assert.equal(await page.getByLabel("Full delivery address").inputValue(), "House 20 Main Road");

    // Back/Forward discards the old form even when the verified account is the same.
    await page.evaluate(() => window.dispatchEvent(new PageTransitionEvent("pagehide", {persisted: true})));
    assert.equal(await locationSelected.count(), 0);
    assert.equal(await page.locator("#delivery-address").count(), 0);
    const finishRestoredIdentity = delayIdentityResponses();
    const restoredIdentity = page.waitForRequest(privateSessionRequest);
    await page.evaluate(() => window.dispatchEvent(new PageTransitionEvent("pageshow", {persisted: true})));
    await restoredIdentity;
    assert.equal(await savedAddress.count(), 0);
    finishRestoredIdentity();
    await page.getByRole("button", {name: "Enter address details"}).waitFor();
    await savedAddress.waitFor();
    assert.equal(await locationSelected.count(), 0);
    assert.equal(await page.locator("#delivery-locality").inputValue(), "");
    assert.equal(await page.locator("#delivery-postal-code").inputValue(), "");
    assert.equal(await review.count(), 0);

    // If the session expires while backgrounded, the fresh response cannot restore saved addresses.
    await savedAddress.selectOption("10");
    await chooseLocation();
    await setVisibility("hidden");
    customerSignedIn = false;
    const signedOutIdentity = page.waitForResponse(r => privateSessionRequest(r.request()));
    await setVisibility("visible");
    await signedOutIdentity;
    await page.getByRole("button", {name: "Enter address details"}).waitFor();
    assert.equal(await savedAddress.count(), 0);
    assert.equal(await locationSelected.count(), 0);
    assert.equal(await page.locator("#delivery-locality").inputValue(), "");
    assert.equal(await page.evaluate(() => JSON.parse(localStorage.getItem("gokul-cart")).items.length), 1);

    // A late verification-panel read cannot leave a previous account's address book available.
    customerSignedIn = true;
    customerPhone = "+919876543210";
    await page.goto(`${base}/delivery/check?address-owner=1`);
    await savedAddress.selectOption("10");
    await page.getByText("Confirm the spot on the map for this saved address.", {exact: true}).waitFor();
    await page.locator("#delivery-service-date").fill(today);
    await chooseLocation();
    assert.equal(await page.locator("#delivery-locality").inputValue(), "Main Road");
    assert.equal(await page.locator("#delivery-postal-code").inputValue(), "226001");
    assert.equal(await page.locator("#delivery-service-date").inputValue(), today);
    assert.equal(await locationSelected.count(), 1);
    assert.equal(await page.locator("#delivery-locality").evaluate(input => input.form.checkValidity()), true);
    const finishNewAddressBook = delayIdentityResponses(true);
    customerPhone = "+919000000001";
    await Promise.all([
        page.waitForRequest(r => new URL(r.url()).pathname === "/api/storefront/delivery/quote" && r.method() === "POST"),
        page.waitForRequest(privateSessionRequest),
        checkArea.click()
    ]);
    assert.equal(await savedAddress.count(), 0);
    finishNewAddressBook();
    await savedAddress.getByRole("option", {name: "Other home · Other locality", exact: true}).waitFor({state: "attached"});
    assert.equal(await savedAddress.getByRole("option", {name: "Home · Main Road", exact: true}).count(), 0);

    // Backgrounding before initial identity discovery still requires a new foreground read.
    customerPhone = "+919876543210";
    const finishHiddenInitialIdentity = delayIdentityResponses();
    const hiddenInitialIdentity = page.waitForRequest(privateSessionRequest);
    await page.goto(`${base}/delivery/check?initial-background=1`);
    await hiddenInitialIdentity;
    await page.getByRole("button", {name: "Enter address details"}).waitFor();
    if (!await page.locator("#delivery-locality").isVisible()) {
        await page.getByRole("button", {name: "Enter address details"}).click();
    }
    await page.locator("#delivery-locality").fill("Main Road");
    await page.locator("#delivery-postal-code").fill("226001");
    await page.locator("#delivery-service-date").fill(today);
    await chooseLocation();
    const finishPublicQuote = delayNextAreaQuote(false);
    await Promise.all([
        page.waitForRequest(r => new URL(r.url()).pathname === "/api/storefront/delivery/quote" && r.method() === "POST"),
        checkArea.click()
    ]);
    await setVisibility("hidden");
    const hiddenResponse = page.waitForResponse(r => privateSessionRequest(r.request()));
    finishHiddenInitialIdentity();
    await (await hiddenResponse).finished();
    assert.equal(await savedAddress.count(), 0);
    const finishVisibleIdentity = delayIdentityResponses();
    customerSignedIn = false;
    const visibleIdentity = page.waitForRequest(privateSessionRequest);
    await setVisibility("visible");
    await visibleIdentity;
    finishPublicQuote();
    assert.equal(await savedAddress.count(), 0);
    finishVisibleIdentity();
    await review.waitFor();
    assert.equal(await savedAddress.count(), 0);
    assert.equal(await review.isEnabled(), false);

    await page.goto(`${base}/admin/order-desk?branch=1`);
    const resume = page.getByRole("button", {name: "Resume checkout", exact: true});
    await resume.click();
    await page.getByRole("button", {name: "Confirm resume checkout"}).click();
    await page.getByText("The checkout pause changed. Review the latest branch status before resuming.").waitFor();
    assert.equal(paused, true);
    await resume.click();
    const confirmResume = page.getByRole("button", {name: "Confirm resume checkout"});
    await confirmResume.waitFor();
    pauseToken = laterPause;
    await page.evaluate(() => document.dispatchEvent(new Event("visibilitychange")));
    await page.getByText("Another order timed out. Review the updated pause before confirming.").waitFor();
    assert.equal(await confirmResume.count(), 0);
    assert.equal(resumeAttempts, 1);
    await resume.click();
    await confirmResume.click();
    await page.getByText("Branch checkout resumed.", {exact: true}).waitFor();
    assert.equal(await page.getByRole("button", {name: "Save settings", exact: true}).count(), 0);
    assert.equal(paused, false);
    const queue = page.getByRole("region", {name: "Paid orders awaiting branch acceptance"});
    await queue.getByRole("button", {name: "Decline", exact: true}).click();
    await queue.getByText("Enter a reason before declining an order.").waitFor();
    assert.equal(decisions, 0);
    await queue.getByRole("button", {name: "Accept", exact: true}).click();
    await queue.getByText(/Decision could not be confirmed/).waitFor();
    await queue.getByRole("button", {name: "Accept", exact: true}).click();
    await queue.getByText("Accepted · Duty lead one", {exact: true}).waitFor();
    assert.equal(decisions, 2);
    await page.getByLabel("Branch", {exact: true}).selectOption("2");
    await queue.waitFor({state: "hidden"});
    await page.getByLabel("Branch", {exact: true}).selectOption("1");
    await queue.getByText("Accepted · Duty lead one", {exact: true}).waitFor();
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true);

    const other = await context.newPage();
    await other.goto(`${base}/about`);
    signedIn = false;
    await other.evaluate(() => localStorage.setItem("gokul-admin-session-revision", crypto.randomUUID()));
    await page.waitForURL("**/admin/login");
    await queue.waitFor({state: "hidden"});
    customerSignedIn = true;
    // An address-book outage must not prevent a customer using a confirmed pin for this order.
    rejectSavedPin = true;
    await page.goto(`${base}/delivery/check?location=1`);
    await savedAddress.selectOption("10");
    await chooseLocation();
    const locationMap = page.getByLabel("Delivery location map");
    const deliveryPin = locationMap.getByTitle("Delivery pin", {exact: true});
    await deliveryPin.waitFor();
    await page.waitForFunction(() => {
        const map = document.querySelector('[aria-label="Delivery location map"]')?.getBoundingClientRect();
        const pin = document.querySelector('[title="Delivery pin"]')?.getBoundingClientRect();
        return map && pin && Math.abs((pin.left + pin.width / 2) - (map.left + map.width / 2)) <= 3
            && Math.abs(pin.bottom - (map.top + map.height / 2)) <= 3;
    });
    await page.getByRole("button", {name: "Confirm delivery location"}).click();
    const continueWithoutSaving = page.getByRole("button", {name: "Continue without saving"});
    assert.equal(await continueWithoutSaving.count(), 0);
    for (let attempt = 1; attempt <= 2; attempt++) {
        await page.getByRole("button", {name: "Use this location"}).click();
        await continueWithoutSaving.waitFor();
        assert.equal(rejectedPinWrites, attempt);
    }
    await continueWithoutSaving.click();
    await page.waitForURL("**/menu");
    assert.equal(rejectedPinWrites, 2);
    assert.deepEqual(retainedPin, {});
    await page.locator('a[data-ordering-target="cart"][href="/delivery/check"]').click();
    await page.getByText("Deliver to", {exact: true}).waitFor();
    await page.getByText("House 10 Main Road · Main Road", {exact: true}).waitFor();
    await page.getByRole("button", {name: "See delivery times"}).click();
    await page.getByRole("radio", {name: /18:00–19:00 IST/}).waitFor();
    rejectSavedPin = false;

    await page.goto(`${base}/delivery/check?saved-pin=1`);
    await savedAddress.selectOption("10");
    const useMyLocation = page.getByRole("button", {name: "Use my location", exact: true});
    const savePin = page.getByRole("button", {name: "Save pin to this address"});
    await page.evaluate(() => {window.__deliveryTestGps = "previous";});
    await useMyLocation.click();
    await savePin.waitFor();
    assert.equal(await savePin.isDisabled(), true, "a new pin cannot be saved before confirmation");
    await confirmCurrentPin();
    assert.equal(await savePin.isEnabled(), true);
    await page.evaluate(() => {window.__deliveryTestGps = "hold";});
    await useMyLocation.click();
    assert.equal(await savePin.isDisabled(), true, "do not save an earlier pin during a fresh GPS lookup");
    assert.deepEqual(retainedPin, {});
    await page.evaluate(() => window.__finishDeliveryTestGps());
    await confirmCurrentPin();
    await savePin.click();
    await page.getByText("Location saved for next time.").waitFor();
    await page.reload();
    await savedAddress.selectOption("10");
    await locationSelected.waitFor();
    assert.equal(await page.getByLabel("Delivery location map").count(), 0);
    assert.equal(await page.getByLabel("Locality or neighbourhood").inputValue(), "Main Road");
    // A server-detected account switch cannot be bypassed using the skip-save action.
    retainedPin = {};
    await page.goto(`${base}/delivery/check?location=1`);
    await savedAddress.selectOption("10");
    await page.evaluate(() => {window.__deliveryTestGps = true;});
    await useMyLocation.click();
    await page.getByRole("button", {name: "Confirm delivery location"}).click();
    switchAccountOnSavedPin = true;
    await page.getByRole("button", {name: "Use this location"}).click();
    await savedAddress.getByRole("option", {name: "Other home · Other locality", exact: true}).waitFor({state: "attached"});
    assert.equal(await savedAddress.getByRole("option", {name: "Home · Main Road", exact: true}).count(), 0);
    assert.equal(await page.getByRole("button", {name: "Continue without saving"}).count(), 0);
    assert.match(page.url(), /delivery\/check/);
    customerPhone = "+919876543210";
    retainedPin = {latitude: 26.85, longitude: 80.94};

    // Confirm a saved pin before browsing and carry it to the cart without showing the map again.
    await page.goto(`${base}/delivery/check?location=1`);
    await savedAddress.selectOption("10");
    await page.getByLabel("Delivery location map").waitFor();
    await page.evaluate(() => {window.__deliveryTestGps = "hold";});
    await page.getByRole("button", {name: "Use my location", exact: true}).click();
    const confirmDeliveryLocation = page.getByRole("button", {name: "Confirm delivery location"});
    assert.equal(await confirmDeliveryLocation.isDisabled(), true);
    await page.evaluate(() => window.__finishDeliveryTestGps());
    await deliveryPin.waitFor();
    await confirmDeliveryLocation.click();
    assert.equal(await page.getByLabel("House, street or landmark").isVisible(), false);
    await page.getByRole("button", {name: "Use this location"}).click();
    await page.waitForURL("**/menu");
    await page.locator('a[data-ordering-target="cart"][href="/delivery/check"]').click();
    await page.waitForURL("**/delivery/check");
    await page.getByText("Deliver to", {exact: true}).waitFor();
    assert.equal(await page.getByLabel("Delivery location map").count(), 0);
    assert.equal(await page.getByLabel("Locality or neighbourhood").inputValue(), "Main Road");
    await page.getByRole("link", {name: "Schedule for later"}).click();
    await page.getByLabel("Delivery date (IST)").fill(futureDeliveryDate);
    await page.getByRole("button", {name: "See delivery times"}).click();
    await page.getByRole("button", {name: "18:00–19:00 IST"}).click();
    await page.waitForURL("**/menu");
    // A schedule is cart-specific, not a reservation. Show the need to recheck
    // immediately when quantities change, and retain the selection when restored.
    await page.getByRole("link", {name: /18:00–19:00 IST/}).waitFor();
    const updateQuantity = quantity => page.evaluate(quantity => {
        const old = localStorage.getItem("gokul-cart");
        const nextCart = JSON.parse(old);
        nextCart.items[0].quantity = quantity;
        const next = JSON.stringify(nextCart);
        localStorage.setItem("gokul-cart", next);
        window.dispatchEvent(new StorageEvent("storage", {key: "gokul-cart", oldValue: old, newValue: next}));
    }, quantity);
    await updateQuantity(2);
    await page.getByRole("link", {name: "Recheck delivery time"}).waitFor();
    await updateQuantity(1);
    await page.getByRole("link", {name: /18:00–19:00 IST/}).waitFor();
    await page.locator('a[data-ordering-target="cart"][href="/delivery/check"]').click();
    await page.waitForURL("**/delivery/check");
    await page.getByText("Deliver to", {exact: true}).waitFor();
    assert.equal(await page.getByLabel("Delivery date (IST)").count(), 0);
    await page.getByText("Your selected delivery time is still available.").waitFor();
    assert.equal(await page.locator('input[name="delivery-window"]').isChecked(), true);
    await page.getByRole("link", {name: "Change location"}).click();
    await page.getByLabel("Delivery location map").waitFor();
    // Starting a new GPS lookup invalidates the previous windows, including after a reload.
    await page.goto(`${base}/delivery/check?schedule=1`);
    await savedAddress.selectOption("10");
    await page.getByLabel("Delivery date (IST)").fill(futureDeliveryDate);
    await page.evaluate(() => {window.__deliveryTestGps = "previous";});
    await useMyLocation.click();
    await confirmCurrentPin();
    expectedQuoteLatitude = 26.84;
    await checkArea.click();
    const oldWindow = page.getByRole("button", {name: "17:00–18:00 IST"});
    await oldWindow.waitFor();
    await page.evaluate(() => {window.__deliveryTestGps = "hold";});
    await useMyLocation.click();
    await oldWindow.waitFor({state: "detached"});
    assert.equal(await checkArea.isDisabled(), true);
    await page.evaluate(() => window.__finishDeliveryTestGps());
    await confirmCurrentPin();
    expectedQuoteLatitude = 26.85;
    const freshCheck = page.waitForRequest(request => new URL(request.url()).pathname === "/api/storefront/delivery/quote"
        && request.method() === "POST");
    await checkArea.click();
    assert.equal((await freshCheck).postDataJSON().longitude, 80.94);
    await page.getByRole("button", {name: "18:00–19:00 IST"}).click();
    await page.waitForURL("**/menu");
    await page.locator('a[data-ordering-target="cart"][href="/delivery/check"]').click();
    await page.getByText("Your selected delivery time is still available.").waitFor();

    // Block address edits until the save finishes, then persist the later pin with the same address.
    await page.goto(`${base}/delivery/check?location=1`);
    await page.getByRole("button", {name: "Enter address manually"}).click();
    const street = page.getByLabel("House, street or landmark");
    const addressLabel = page.getByLabel("Save for next time (optional)");
    await street.fill("House 12 Main Road");
    await page.getByLabel("Locality or neighbourhood").fill("Main Road");
    await page.getByLabel("Six-digit PIN code").fill("226001");
    await addressLabel.fill("New home");
    let releaseAddressSave;
    heldAddressSave = new Promise(resolve => { releaseAddressSave = resolve; });
    await Promise.all([
        page.waitForRequest(request => new URL(request.url()).pathname === "/api/customer/identity/account/addresses"
            && request.method() === "POST"),
        page.getByRole("button", {name: "Save address", exact: true}).click()
    ]);
    assert.equal(await street.isDisabled(), true);
    assert.equal(await addressLabel.isDisabled(), true);
    assert.equal(await savedAddress.isDisabled(), true);
    releaseAddressSave();
    await page.getByText("Address saved. Choose its spot on the map to use it for delivery.").waitFor();
    await chooseLocation();
    await page.getByRole("button", {name: "Confirm delivery location"}).click();
    await page.getByRole("button", {name: "Use this location"}).click();
    await page.waitForURL("**/menu");
    assert.equal(newPinWrites, 1);
    await page.goto(`${base}/delivery/check?location=1`);
    await savedAddress.selectOption("12");
    await page.getByText("Delivery pin placed. Confirm its position.", {exact: true}).waitFor();
    assert.equal(await page.getByRole("button", {name: "Save pin to this address"}).count(), 0);
    // Superseded GPS callbacks (both success and failure) cannot unlock a second lookup.
    retainedPin = {latitude: 26.84, longitude: 80.93};
    for (const outcome of ["finish", "fail"]) {
        await page.goto(`${base}/delivery/check?location=1`);
        await savedAddress.waitFor();
        await page.evaluate(() => {window.__deliveryTestGps = "hold";});
        await useMyLocation.click();
        await savedAddress.selectOption("10");
        await useMyLocation.click();
        assert.equal(await confirmDeliveryLocation.isDisabled(), true);
        await page.evaluate(async outcome => {
            window.__heldDeliveryTestGps[0][outcome]();
            await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));
        }, outcome);
        assert.equal(await page.getByRole("button", {name: "Finding location..."}).isDisabled(), true);
        assert.equal(await confirmDeliveryLocation.isDisabled(), true, "an older callback must not unlock confirmation");
        await page.evaluate(() => window.__heldDeliveryTestGps[1].finish());
        await useMyLocation.waitFor();
        await page.getByRole("button", {name: "Save pin to this address"}).waitFor();
        await confirmDeliveryLocation.click();
        await page.getByRole("button", {name: "Use this location"}).click();
        await page.waitForURL("**/menu");
    }
    await page.locator('a[data-ordering-target="cart"][href="/delivery/check"]').click();
    await page.getByText("Deliver to", {exact: true}).waitFor();
    const gpsQuote = page.waitForRequest(request => new URL(request.url()).pathname === "/api/storefront/delivery/quote"
        && request.method() === "POST");
    await page.getByRole("button", {name: "See delivery times"}).click();
    assert.equal((await gpsQuote).postDataJSON().latitude, 26.85);

    // Restoring an earlier draft after the address-book response must not replace an active or
    // completed customer GPS choice. Exercise both orders of completion.
    for (const gpsFinishesFirst of [false, true]) {
        const releaseAddresses = delayIdentityResponses(true);
        await page.getByRole("link", {name: "Change location"}).click();
        await page.getByLabel("Delivery location map").waitFor();
        await page.evaluate(() => {window.__deliveryTestGps = "hold";});
        await useMyLocation.click();
        const latitude = gpsFinishesFirst ? 26.85 : 26.84;
        const longitude = gpsFinishesFirst ? 80.94 : 80.93;
        const finishGps = () => page.evaluate(({latitude, longitude}) => window.__finishDeliveryTestGps(latitude, longitude),
            {latitude, longitude});
        if (gpsFinishesFirst) {
            await finishGps();
            await deliveryPin.waitFor();
        }
        releaseAddresses();
        await savedAddress.waitFor();
        if (!gpsFinishesFirst) {
            assert.equal(await page.getByRole("button", {name: "Finding location..."}).isDisabled(), true);
            assert.equal(await confirmDeliveryLocation.count(), 0, "the old draft must not appear during GPS");
            await finishGps();
        }
        await confirmDeliveryLocation.click();
        const freshAddress = page.getByLabel("House, street or landmark");
        assert.equal(await freshAddress.inputValue(), "", "the abandoned draft must not replace the new location");
        await freshAddress.fill("A newly selected delivery address");
        await page.getByLabel("Locality or neighbourhood").fill("Main Road");
        await page.getByLabel("Six-digit PIN code").fill("226001");
        await page.getByRole("button", {name: "Use this location"}).click();
        await page.waitForURL("**/menu");
        await page.locator('a[data-ordering-target="cart"][href="/delivery/check"]').click();
        await page.getByText("Deliver to", {exact: true}).waitFor();
        expectedQuoteLatitude = latitude;
        const newGpsQuote = page.waitForRequest(request => new URL(request.url()).pathname === "/api/storefront/delivery/quote"
            && request.method() === "POST");
        await page.getByRole("button", {name: "See delivery times"}).click();
        assert.equal((await newGpsQuote).postDataJSON().longitude, longitude);
        await page.getByRole("radio", {name: gpsFinishesFirst ? /18:00–19:00 IST/ : /17:00–18:00 IST/}).waitFor();
    }
    // Date/cart updates invalidate availability, not the active GPS lookup. A new GPS point
    // must be displayed and explicitly confirmed before either scheduling or direct checkout.
    const tomorrow = new Intl.DateTimeFormat("en-CA", {timeZone: "Asia/Kolkata"}).format(new Date(Date.now() + 86400000));
    retainedPin = {latitude: 26.84, longitude: 80.93};
    for (const schedule of [true, false]) {
        await page.goto(`${base}/delivery/check${schedule ? "?schedule=1" : ""}`);
        await savedAddress.selectOption("10");
        const date = page.getByLabel("Delivery date (IST)");
        await page.evaluate(() => {window.__deliveryTestGps = "hold";});
        await useMyLocation.click();
        assert.equal(await checkArea.isDisabled(), true);
        await date.fill(tomorrow);
        await page.evaluate(() => {
            const old = localStorage.getItem("gokul-cart");
            const cart = JSON.parse(old);
            cart.items[0].quantity = 2;
            const next = JSON.stringify(cart);
            localStorage.setItem("gokul-cart", next);
            window.dispatchEvent(new StorageEvent("storage", {key: "gokul-cart", oldValue: old, newValue: next}));
        });
        await page.getByText("Your branch or cart changed. Check delivery availability again.").waitFor();
        await page.evaluate(() => window.__finishDeliveryTestGps());
        await useMyLocation.waitFor();
        await mapPin.waitFor();
        assert.equal(await checkArea.isDisabled(), true, "a fresh GPS result is not a confirmed delivery point");
        assert.equal(await page.getByRole("button", {name: "Close map", exact: true}).isDisabled(), true);
        // The form handler must also reject an implicit/programmatic submit, not just a button click.
        const quotesBeforeConfirm = quotes;
        await date.evaluate(input => input.form.requestSubmit());
        assert.equal(quotes, quotesBeforeConfirm);
        await page.getByText("Confirm the delivery location on the map before continuing.").waitFor();
        await confirmCurrentPin();
        expectedQuoteLatitude = 26.85;
        const freshQuote = page.waitForRequest(request => new URL(request.url()).pathname === "/api/storefront/delivery/quote"
            && request.method() === "POST");
        await checkArea.click();
        const data = (await freshQuote).postDataJSON();
        assert.equal(data.latitude, 26.85);
        assert.equal(data.longitude, 80.94);
        assert.equal(data.serviceDate, tomorrow);
        assert.equal(data.items[0].quantity, 2);
        // Restore the cart for the next independent scenario.
        await page.evaluate(() => {
            const old = localStorage.getItem("gokul-cart");
            const cart = JSON.parse(old);
            cart.items[0].quantity = 1;
            const next = JSON.stringify(cart);
            localStorage.setItem("gokul-cart", next);
            window.dispatchEvent(new StorageEvent("storage", {key: "gokul-cart", oldValue: old, newValue: next}));
        });
    }

    // If GPS fails, explicitly verify an existing fallback point instead of silently quoting it.
    await page.goto(`${base}/delivery/check`);
    await savedAddress.selectOption("10");
    await page.evaluate(() => {window.__deliveryTestGps = "hold";});
    await useMyLocation.click();
    await page.evaluate(() => window.__heldDeliveryTestGps[0].fail());
    await page.getByText(/Location is unavailable or permission was declined/).waitFor();
    await mapPin.waitFor();
    assert.equal(await checkArea.isDisabled(), true);
    await confirmCurrentPin();
    expectedQuoteLatitude = 26.84;
    const fallbackQuote = page.waitForRequest(request => new URL(request.url()).pathname === "/api/storefront/delivery/quote"
        && request.method() === "POST");
    await checkArea.click();
    assert.equal((await fallbackQuote).postDataJSON().latitude, 26.84);
    // A manually chosen entry path supersedes a pending GPS callback.
    await page.goto(`${base}/delivery/check?location=1`);
    await savedAddress.waitFor();
    await page.evaluate(() => {window.__deliveryTestGps = "hold";});
    await useMyLocation.click();
    await page.getByRole("button", {name: "Enter address manually"}).click();
    await page.evaluate(() => window.__finishDeliveryTestGps());
    await page.getByLabel("House, street or landmark").waitFor();
    assert.equal(await page.getByLabel("Delivery location map").count(), 0);
    assert.equal(await confirmDeliveryLocation.count(), 0);

    // If POST succeeds and PUT fails, the address exists and retry only writes its pin.
    await page.goto(`${base}/delivery/check?location=1`);
    await savedAddress.waitFor();
    await chooseLocation();
    await confirmDeliveryLocation.click();
    await page.getByLabel("House, street or landmark").fill("Another delivery address");
    await page.getByLabel("Locality or neighbourhood").fill("Main Road");
    await page.getByLabel("Six-digit PIN code").fill("226001");
    await page.getByLabel("Save for next time (optional)").fill("Another home");
    const addressPostsBefore = newAddressPosts;
    rejectNewPin = true;
    await page.getByRole("button", {name: "Use this location"}).click();
    await page.getByRole("button", {name: "Continue without saving"}).waitFor();
    assert.equal(await savedAddress.inputValue(), "12");
    rejectNewPin = false;
    await page.getByRole("button", {name: "Use this location"}).click();
    await page.waitForURL("**/menu");
    assert.equal(newAddressPosts, addressPostsBefore + 1);
    // Modern storefront: a previously confirmed saved pin needs no second GPS/map confirmation.
    modernDelivery = true;
    heldMenuPreview=new Promise(resolve=>{releaseMenuPreview=resolve;});
    // The following modern flow selects the fresh saved pin, unlike the preceding GPS fallback.
    expectedQuoteLatitude = 26.85;
    await mkdir("/tmp/gokul-layouts", {recursive:true});
    retainedPin = {latitude: 26.85, longitude: 80.94};
    await page.goto(`${base}/delivery/check?location=1`);
    await page.getByRole("button", {name: /Home House 10 Main Road/}).waitFor();
    await page.locator('.gokul-mobile-launch').waitFor({state:'hidden'});
    await page.screenshot({path:"/tmp/gokul-layouts/delivery-address-390.png",fullPage:true});
    assert.equal(await page.getByLabel("Delivery location map").count(),0,"saved addresses do not open the map automatically");
    await page.getByRole("button", {name: /Home House 10 Main Road/}).click();
    assert.equal(await confirmDeliveryLocation.count(), 0);
    locationCovered=false;
    await page.getByRole("button", {name: "Use this location"}).click();
    await page.getByText("Delivery is not available at this address. Choose another location or pickup.").waitFor();
    assert.equal(locationChecks,1);
    pinUnreachable=true;
    await page.getByRole("button", {name: "Use this location"}).click();
    await page.getByText("Move your map pin to an accessible entrance, or choose pickup.").waitFor();
    pinUnreachable=false;
    transitLimited=true;
    await page.getByRole("button", {name: "Use this location"}).click();
    await page.getByText("This address is outside our delivery time range. Choose another location or pickup.").waitFor();
    transitLimited=false;
    locationCovered=true;
    locationPaused=true;
    await page.getByRole("button", {name: "Use this location"}).click();
    await page.getByText("Delivery is temporarily paused. Please try again later or choose pickup.",{exact:true}).waitFor();
    assert.equal(await page.getByRole("button",{name:"Schedule for later",exact:true}).count(),0);
    locationPaused=false;
    locationServiceUnavailable=true;
    await page.getByRole("button", {name: "Use this location"}).click();
    await page.getByText("Delivery is temporarily unavailable. Your location is still selected. Please try again shortly.").waitFor();
    await page.getByRole("link",{name:"Switch to pickup · keep cart"}).waitFor();
    assert.equal(await confirmDeliveryLocation.count(),0);
    locationServiceUnavailable=false;
    // A late successful retry must not restore delivery after the explicit pickup action.
    let releasePickupRace;
    heldLocationCheck=new Promise(resolve=>{releasePickupRace=resolve;});
    const retryRequest = page.waitForRequest(req=>new URL(req.url()).pathname==="/api/storefront/delivery/location-check");
    await page.getByRole("button", {name: "Use this location"}).click();
    await retryRequest;
    await page.getByRole("link",{name:"Switch to pickup · keep cart"}).click();
    releasePickupRace();
    heldLocationCheck=undefined;
    await page.waitForURL("**/menu");
    await page.getByRole("region",{name:"Ordering method"}).getByRole("link",{name:"Delivery",exact:true}).waitFor();
    await page.goto(`${base}/delivery/check?location=1`);
    await page.getByRole("button", {name: /Home House 10 Main Road/}).click();
    const beforeLocationRecovery=locationChecks;
    await page.getByRole("button", {name: "Use this location"}).click();
    await page.waitForURL("**/menu");
    assert.equal(locationChecks,beforeLocationRecovery+1);
    const fulfilment = page.getByRole("region", {name: "Ordering method"});
    await fulfilment.getByText("Delivery", {exact: true}).waitFor();
    await fulfilment.getByText("Main Road", {exact: true}).waitFor();
    await page.locator('.delivery-menu-skeleton').waitFor();
    assert.equal(await page.locator('.menu-card-open').count(),0,'pending delivery preview must not show false unavailable dishes');
    releaseMenuPreview();
    await page.getByRole('heading',{name:'Your delivery menu',exact:true}).waitFor();
    assert.equal(await page.getByText('Ordering from',{exact:true}).isVisible(),true);
    assert.equal(await page.getByText('Pickup branch',{exact:true}).isVisible(),false,'delivery fallback menu never labels the source a pickup branch');
    assert.equal(await page.getByText(/You'll select a convenient pickup time/).isVisible(),false);
    await page.locator('.gokul-mobile-launch').waitFor({state:'hidden'});
    await page.locator(".delivery-menu-skeleton").waitFor({state:"hidden"});
    assert.equal(await page.locator("#menu-offers-open").count(),0,"pickup-only offers cannot appear in delivery mode when the flag is on");
    await page.screenshot({path:"/tmp/gokul-layouts/delivery-menu-390.png"});
    await fulfilment.getByRole("link", {name:"Schedule for later"}).click();
    await page.getByRole("heading", {name:"Schedule delivery"}).waitFor();
    await page.getByRole("button", {name:"Today",exact:true}).waitFor();
    await page.screenshot({path:"/tmp/gokul-layouts/delivery-schedule-390.png",fullPage:true});
    await page.setViewportSize({width:320,height:800});
    assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=window.innerWidth),true);
    await page.setViewportSize({width:390,height:844});
    await page.getByLabel("Delivery date (IST)").fill(futureDeliveryDate);
    const suggested = await page.getByLabel("Preferred arrival time (IST)").inputValue();
    assert.equal(suggested,"12:00","a future date gets one stable, editable suggestion");
    await page.getByLabel("Preferred arrival time (IST)").fill("18:30");
    await page.getByRole("button",{name:"Show menu"}).click();
    await fulfilment.getByText("Main Road",{exact:true}).waitFor();
    await fulfilment.getByText(futureDeliveryDate+" · 18:30 IST",{exact:true}).waitFor();
    const menuCard=page.locator("#gokul-product-"+product.id);
    const menuIncrease=menuCard.getByRole("button",{name:"Add one more "+product.name,exact:true});
    await menuIncrease.waitFor();
    quoteConnectionFailures=1;
    const beforeMenuIncrease=quotes;
    await menuIncrease.click();
    await page.waitForFunction(()=>JSON.parse(localStorage.getItem("gokul-cart")).items[0].quantity===2);
    assert.equal(quotes,beforeMenuIncrease+2,"menu Add recovers a dropped connection without a second tap");
    await menuCard.getByRole("button",{name:"Remove one "+product.name,exact:true}).click();
    await page.waitForFunction(()=>JSON.parse(localStorage.getItem("gokul-cart")).items[0].quantity===1);
    rejectDeliveryPrice = true;
    quoteThrottleResponses=1;
    const beforeCheckoutQuotes=quotes;
    const modernQuote = page.waitForRequest(request=>new URL(request.url()).pathname==="/api/storefront/delivery/quote" && request.method()==="POST");
    await page.locator('a[data-ordering-target="cart"][href="/delivery/check"]').click();
    const modernRequest = (await modernQuote).postDataJSON();
    assert.equal(modernRequest.latitude,26.85);
    assert.equal(modernRequest.longitude,80.94);
    assert.equal(modernRequest.preferredArrival,"18:30");
    await page.getByText(/Add items to reach the ₹500 minimum order/).waitFor();
    assert.equal(quotes,beforeCheckoutQuotes+2,"checkout estimate retries a transient 503");
    assert.equal(await page.getByRole("button",{name:"Review delivery price"}).count(),0);
    assert.equal(await page.getByRole("button",{name:"Increase "+product.name}).isEnabled(),true);
    rejectDeliveryPrice = false;
    changedDeliveryPrice = true;
    const beforeValidEstimate = quotes;
    await page.getByRole("button",{name:"Check delivery estimate"}).click();
    await page.getByRole("button",{name:"Confirm address & pay"}).waitFor();
    await page.waitForTimeout(700);
    assert.equal(quotes, beforeValidEstimate + 1, "account revalidation must not restart a successful public estimate");
    assert.equal(await page.getByRole("navigation",{name:"Primary navigation"}).count(),0);
    assert.equal(await page.getByRole("button",{name:"Increase "+product.name}).isVisible(),true);

    // Saving edited contact details triggers automatic pricing. Hold a quantity
    // check across that timer: the old cart must never be priced while it is being edited.
    await page.getByRole("button",{name:"Edit",exact:true}).click();
    const contactName=page.getByLabel("Your name",{exact:true});
    const originalName=await contactName.inputValue();
    const editedRecipient = originalName + " recipient";
    await contactName.fill(editedRecipient);
    const beforeQuantityQuotes = quotes;
    const beforeQuantityIdentityReads = privateIdentityReads;
    const completeQuantity=delayNextAreaQuote(false);
    const quantityRequest=page.waitForRequest(r=>new URL(r.url()).pathname==="/api/storefront/delivery/quote"
        && r.method()==="POST" && r.postDataJSON().items[0].quantity===2);
    await page.getByRole("button",{name:"Increase "+product.name}).click();
    await quantityRequest;
    const pricesDuringEdit=acceptedPriceRequests;
    await page.getByRole("button",{name:"Save details",exact:true}).click();
    await page.waitForTimeout(600);
    assert.equal(acceptedPriceRequests,pricesDuringEdit,"automatic pricing waits for the quantity check");
    const updatedPrice=page.waitForRequest(r=>new URL(r.url()).pathname==="/api/storefront/delivery/accepted-quote"
        && r.method()==="POST" && r.postDataJSON().quote.items[0].quantity===2);
    completeQuantity();
    await page.waitForFunction(()=>JSON.parse(localStorage.getItem("gokul-cart")).items[0].quantity===2);
    assert.equal((await updatedPrice).postDataJSON().customerName, editedRecipient,
        "same-account estimate refresh must retain the edited recipient in the price request");
    await page.getByRole("button",{name:"Confirm address & pay"}).waitFor();
    await page.getByText(editedRecipient,{exact:true}).waitFor();
    await page.waitForTimeout(700);
    assert.equal(quotes, beforeQuantityQuotes + 2, "quantity preflight and one new estimate, without a quote loop");
    assert.equal(privateIdentityReads, beforeQuantityIdentityReads + 1, "new estimate still checks the authoritative account once");
    await page.getByRole("button",{name:"Reduce "+product.name}).click();
    await page.waitForFunction(()=>JSON.parse(localStorage.getItem("gokul-cart")).items[0].quantity===1);
    await page.getByRole("button",{name:"Confirm address & pay"}).waitFor();

    quoteConnectionFailures=1;
    const beforeIncrease=quotes;
    await page.getByRole("button",{name:"Increase "+product.name}).click();
    await page.waitForFunction(()=>JSON.parse(localStorage.getItem("gokul-cart")).items[0].quantity===2);
    assert.ok(quotes>=beforeIncrease+2,"quantity increase retries a transient connection failure");
    await page.getByRole("button",{name:"Reduce "+product.name}).click();
    await page.waitForFunction(()=>JSON.parse(localStorage.getItem("gokul-cart")).items[0].quantity===1);
    await page.getByRole("button",{name:"Confirm address & pay"}).waitFor();
    await page.getByRole("heading",{name:"Bill details"}).waitFor();
    await page.getByText("₹30.00",{exact:true}).first().waitFor();
    await page.getByText("₹350.00",{exact:true}).first().waitFor();
    const confirmedCartLine=page.getByRole("region",{name:"Your cart"}).getByText(/₹320.00.*Price updated/);
    await confirmedCartLine.waitFor();
    assert.equal(await page.getByRole("region",{name:"Your cart"}).getByText(/₹300.00/).count(),0,"cached price must not be shown once the backend confirms a new price");
    changedDeliveryPrice = false;
    assert.equal(await page.getByText("₹10.00",{exact:true}).count(),0,"routing fee is not the customer fee");
    assert.equal(await page.getByRole("button",{name:"Review delivery price"}).count(),0);
    await page.getByText("Confirmed estimate",{exact:true}).waitFor();
    await page.evaluate(()=>window.scrollTo(0,0));
    await page.screenshot({path:"/tmp/gokul-layouts/delivery-checkout-390.png",fullPage:true});
    await page.getByText(/6:25.*6:40/).waitFor();
    assert.equal(await page.getByText(/6:20.*7:00/).count(),0,"only the revalidated estimate is displayed");
    assert.equal(await page.locator('input[name="delivery-window"]').count(),0);
    const actualTime = Date.now();
    const previousPriceCount = acceptedPriceRequests;
    await page.clock.setFixedTime(new Date(actualTime + 601000));
    const refreshedPrice = page.waitForRequest(request=>new URL(request.url()).pathname==="/api/storefront/delivery/accepted-quote");
    await page.evaluate(()=>window.dispatchEvent(new Event("focus")));
    await refreshedPrice;
    await page.getByRole("button",{name:"Confirm address & pay"}).waitFor();
    assert.ok(acceptedPriceRequests > previousPriceCount);
    await page.clock.setFixedTime(new Date(actualTime));
    // Changing the actual address must recheck the requested date and keep the scheduled time.
    await page.getByRole("link",{name:"Change address",exact:true}).click();
    await page.getByRole("button",{name:/Home House 10 Main Road/}).click();
    await page.getByRole("button",{name:"Edit details",exact:true}).click();
    await page.getByLabel("House, street or landmark").fill("Updated delivery address");
    assert.equal(await page.getByRole("button",{name:"Use this location"}).isDisabled(),true,"editing a saved destination revokes its confirmation");
    const locationChecksBeforePin=locationChecks;
    await page.getByRole("button",{name:"Review map pin",exact:true}).click();
    await confirmCurrentPin();
    assert.equal(locationChecks,locationChecksBeforePin,"no location check was made before explicit pin confirmation");
    const addressChangeQuote=page.waitForRequest(request=>new URL(request.url()).pathname==="/api/storefront/delivery/quote"&&request.method()==="POST");
    await page.getByRole("button",{name:"Use this location"}).click();
    const changedAddressRequest=(await addressChangeQuote).postDataJSON();
    assert.equal(lastLocationRequest.serviceDate,futureDeliveryDate);
    assert.equal(lastLocationRequest.preferredArrival,"18:30");
    assert.equal(changedAddressRequest.serviceDate,futureDeliveryDate);
    assert.equal(changedAddressRequest.preferredArrival,"18:30");
    await page.getByRole("button",{name:"Confirm address & pay"}).waitFor();
    await page.getByText("Updated delivery address",{exact:true}).first().waitFor();
    await page.getByRole("link",{name:"Back to menu"}).click();
    await fulfilment.getByText("Main Road",{exact:true}).waitFor();
    // A temporary loss of the scheduled window must not discard the saved preference
    // when immediate delivery is also impossible at checkout.
    allWindowsHeld=true;
    await page.locator('a[data-ordering-target="cart"][href="/delivery/check"]').click();
    await page.getByRole("button",{name:"Deliver as soon as possible"}).click();
    await page.getByRole("button",{name:"Browse available items"}).waitFor();
    locationCovered=false;
    await page.getByRole("button",{name:"Browse available items"}).click();
    await page.getByText("Delivery is not available right now. Choose another time or pickup.",{exact:true}).waitFor();
    assert.equal(lastLocationRequest.preferredArrival,undefined);
    assert.equal(await page.evaluate(()=>JSON.parse(localStorage.getItem("gokul-cart")).items[0].quantity),1);
    await page.getByRole("link",{name:"Keep scheduled delivery"}).click();
    await fulfilment.getByText(futureDeliveryDate+" · 18:30 IST",{exact:true}).waitFor();
    locationCovered=true;
    // A successful explicit switch keeps the customer at checkout and obtains a new total.
    await page.clock.setFixedTime(new Date(today+"T18:00:00+05:30"));
    await page.locator('a[data-ordering-target="cart"][href="/delivery/check"]').click();
    await page.getByRole("button",{name:"Deliver as soon as possible"}).waitFor();
    allWindowsHeld=false;
    const immediateCheckoutQuote=page.waitForRequest(request=>new URL(request.url()).pathname==="/api/storefront/delivery/quote" && request.method()==="POST");
    await page.getByRole("button",{name:"Deliver as soon as possible"}).click();
    const immediateCheckoutRequest=(await immediateCheckoutQuote).postDataJSON();
    assert.equal(immediateCheckoutRequest.serviceDate,today);
    assert.equal(immediateCheckoutRequest.preferredArrival,undefined);
    await page.getByRole("button",{name:"Confirm address & pay"}).waitFor();
    assert.equal(new URL(page.url()).pathname,"/delivery/check");
    await page.getByRole("link",{name:"Back to menu"}).click();
    await fulfilment.getByText("As soon as possible",{exact:true}).waitFor();
    await fulfilment.getByRole("link",{name:"Schedule for later"}).click();
    await page.getByLabel("Delivery date (IST)").fill(futureDeliveryDate);
    await page.getByLabel("Preferred arrival time (IST)").fill("18:30");
    await page.getByRole("button",{name:"Show menu"}).click();
    await fulfilment.getByText(futureDeliveryDate+" · 18:30 IST",{exact:true}).waitFor();
    await fulfilment.getByRole("link",{name:"Change time"}).click();
    await page.getByLabel("Preferred arrival time (IST)").fill("18:40");
    // The mocked same-day quote closes at 18:50 IST; use a deterministic live window.
    await page.clock.setFixedTime(new Date(today+"T18:00:00+05:30"));
    allWindowsHeld=true;
    quoteThrottleResponses=1;
    const beforeAsapQuotes=quotes;
    const unavailableAsap=page.waitForRequest(request=>new URL(request.url()).pathname==="/api/storefront/delivery/quote" && request.method()==="POST");
    await page.getByRole("button",{name:"As soon as possible",exact:true}).click();
    const asapRequest=(await unavailableAsap).postDataJSON();
    assert.equal(asapRequest.serviceDate,today);
    assert.equal(asapRequest.preferredArrival,undefined);
    await page.getByText("No delivery windows are currently available.",{exact:true}).waitFor();
    assert.equal(new URL(page.url()).searchParams.get("schedule"),"1");
    assert.equal(await page.evaluate(()=>JSON.parse(localStorage.getItem("gokul-cart")).items.length),1);
    assert.equal(quotes,beforeAsapQuotes+2,"schedule quote retries a transient 503");
    await page.getByRole("link",{name:"Keep scheduled delivery"}).click();
    await fulfilment.getByText(futureDeliveryDate+" · 18:30 IST",{exact:true}).waitFor();
    await fulfilment.getByRole("link",{name:"Change time"}).click();
    await page.getByRole("button",{name:"As soon as possible",exact:true}).click();
    await page.getByRole("button",{name:"Browse available items"}).waitFor();
    locationCovered=false;
    await page.getByRole("button",{name:"Browse available items"}).click();
    await page.getByText("Delivery is not available right now. Choose another time or pickup.",{exact:true}).waitFor();
    assert.equal(lastLocationRequest.serviceDate,today);
    assert.equal(lastLocationRequest.preferredArrival,undefined);
    assert.equal(new URL(page.url()).searchParams.get("schedule"),"1");
    assert.equal(await page.evaluate(()=>JSON.parse(localStorage.getItem("gokul-cart")).items.length),1);
    locationCovered=true;
    locationThrottleResponses=1;
    const beforeBrowseChecks=locationChecks;
    await page.getByRole("button",{name:"Browse available items"}).click();
    await page.waitForURL("**/menu");
    await fulfilment.getByText("As soon as possible",{exact:true}).waitFor();
    assert.equal(locationChecks,beforeBrowseChecks+2,"ASAP location check retries a transient 429");
    assert.equal(await page.evaluate(()=>JSON.parse(localStorage.getItem("gokul-cart")).items.length),1);
    allWindowsHeld=false;
    await fulfilment.getByRole("link",{name:"Schedule for later"}).click();
    await page.getByLabel("Delivery date (IST)").fill(futureDeliveryDate);
    await page.getByLabel("Preferred arrival time (IST)").fill("18:30");
    await page.getByRole("button",{name:"Show menu"}).click();
    await fulfilment.getByText(futureDeliveryDate+" · 18:30 IST",{exact:true}).waitFor();
    await fulfilment.getByRole("link",{name:"Change time"}).click();
    await page.getByLabel("Preferred arrival time (IST)").fill("18:40");
    const finishSupersededSchedule = delayNextAreaQuote(false);
    const pendingSchedule = page.waitForRequest(request=>new URL(request.url()).pathname==="/api/storefront/delivery/quote" && request.method()==="POST");
    await page.getByRole("button",{name:"Show menu"}).click();
    await pendingSchedule;
    await page.getByRole("button",{name:"As soon as possible",exact:true}).click();
    finishSupersededSchedule();
    await page.waitForURL("**/menu");
    await fulfilment.getByText("Main Road",{exact:true}).waitFor();
    await fulfilment.getByText("As soon as possible",{exact:true}).waitFor();
    assert.equal(await fulfilment.getByText(futureDeliveryDate+" · 18:30 IST",{exact:true}).count(),0);
    // An idle ASAP checkout must hide the expired promise and automatically request the next one.
    await page.clock.setFixedTime(new Date(today+"T18:49:00+05:30"));
    await page.locator('a[data-ordering-target="cart"][href="/delivery/check"]').click();
    await page.getByText(/6:2[05].*7:00/).waitFor();
    await page.getByRole("button",{name:"Confirm address & pay"}).waitFor();
    nextAsapWindow = true;
    const refreshedAsap = page.waitForRequest(request=>new URL(request.url()).pathname==="/api/storefront/delivery/quote" && request.method()==="POST");
    await page.clock.setFixedTime(new Date(today+"T18:51:00+05:30"));
    await page.evaluate(()=>document.dispatchEvent(new Event("visibilitychange")));
    await refreshedAsap;
    await page.getByText(/7:2[05].*8:00/).waitFor();
    assert.equal(await page.getByText(/6:20.*7:00/).count(),0);
    await page.clock.setFixedTime(new Date());
    await page.getByRole("link",{name:"Back to menu"}).click();
    await fulfilment.getByText("Main Road",{exact:true}).waitFor();
    await page.reload();
    await fulfilment.getByText("Choose delivery address",{exact:true}).waitFor();
    assert.equal(await fulfilment.getByText("Main Road",{exact:true}).count(),0);
    await fulfilment.getByRole("button", {name: "Pickup", exact: true}).click();
    await fulfilment.getByRole("link", {name: "Delivery", exact: true}).waitFor();
    assert.equal(await fulfilment.getByText("Main Road", {exact: true}).count(), 0);
    assert.equal(await page.evaluate(() => JSON.parse(localStorage.getItem("gokul-cart")).items.length), 1);
    // An unassigned new customer can select an address without choosing a branch.
    await page.goto(`${base}/delivery/check?location=1`);
    await page.getByRole("button", {name: /Home House 10 Main Road/}).waitFor();
    await page.evaluate(()=>{
        localStorage.removeItem("gokul-selected-branch");
        localStorage.removeItem("gokul-cart");
        window.dispatchEvent(new Event("gokul-branch-change"));
        window.dispatchEvent(new Event("gokul-cart-change"));
    });
    onlyAlternateCovered=true;
    await page.getByRole("button", {name: /Home House 10 Main Road/}).click();
    await page.getByRole("button", {name:"Use this location"}).click();
    await page.waitForURL("**/menu");
    assert.equal(await page.evaluate(()=>JSON.parse(localStorage.getItem("gokul-selected-branch")).id),alternate.id);
    // Returning pickup customer with an empty cart must also find the covering branch.
    await page.evaluate((branch)=>{
        localStorage.setItem("gokul-selected-branch",JSON.stringify(branch));
        localStorage.removeItem("gokul-cart");
    },branch);
    await page.goto(`${base}/delivery/check?location=1`);
    await page.getByRole("button",{name:/Home House 10 Main Road/}).click();
    let releasePrimaryLocation;
    holdPrimaryLocation=new Promise(resolve=>{releasePrimaryLocation=resolve;});
    const alternateStarted=new Promise(resolve=>{alternateLocationStarted=resolve;});
    await page.getByRole("button",{name:"Use this location"}).click();
    try {
        await Promise.race([alternateStarted,new Promise((_,reject)=>setTimeout(()=>reject(new Error("Alternate branch waited for the slow primary")),4000))]);
        // The eligible branch must actually open the menu while the primary request is held.
        await page.waitForURL("**/menu",{timeout:4000});
    } finally {
        releasePrimaryLocation();
        holdPrimaryLocation=undefined;
        alternateLocationStarted=undefined;
    }
    assert.equal(await page.evaluate(()=>JSON.parse(localStorage.getItem("gokul-selected-branch")).id),alternate.id);
    // Empty carts also need a feasible scheduled delivery time, before entering the menu.
    await fulfilment.getByRole("link",{name:"Schedule for later"}).click();
    await page.getByLabel("Delivery date (IST)").fill(futureDeliveryDate);
    await page.getByLabel("Preferred arrival time (IST)").fill("03:00");
    const beforeEmptySchedule=locationChecks;
    await page.getByRole("button",{name:"Show menu"}).click();
    await page.getByText("Delivery is not available at your selected time. Choose another time or pickup.",{exact:true}).waitFor();
    assert.equal(locationChecks,beforeEmptySchedule+2);
    assert.equal(lastLocationRequest.preferredArrival,"03:00");
    assert.equal(new URL(page.url()).searchParams.get("schedule"),"1");
    // The selected branch has no capacity at this time, but another covering branch does.
    onlyAlternateCovered=false;
    scheduledOnlyBranch=branch.id;
    await page.getByLabel("Preferred arrival time (IST)").fill("18:30");
    await page.getByRole("button",{name:"Show menu"}).click();
    await page.waitForURL("**/menu");
    await fulfilment.getByText(futureDeliveryDate+" · 18:30 IST",{exact:true}).waitFor();
    assert.equal(await page.evaluate(()=>JSON.parse(localStorage.getItem("gokul-selected-branch")).id),branch.id);
    scheduledOnlyBranch=undefined;
    onlyAlternateCovered=true;
    await fulfilment.getByRole("link",{name:"Change time"}).click();
    locationCovered=false;
    await page.getByRole("button",{name:"As soon as possible",exact:true}).click();
    await page.getByText("Delivery is not available right now. Choose another time or pickup.",{exact:true}).waitFor();
    assert.equal(new URL(page.url()).searchParams.get("schedule"),"1");
    assert.equal(lastLocationRequest.preferredArrival,undefined);
    assert.equal(lastLocationRequest.serviceDate,today);
    locationCovered=true;
    await page.getByRole("button",{name:"As soon as possible",exact:true}).click();
    await page.waitForURL("**/menu");
    assert.equal(await page.evaluate(()=>JSON.parse(localStorage.getItem("gokul-selected-branch")).id),alternate.id);
    deferLocationMenu=true;
    plannedDeliveryProduction=false;
    await page.evaluate(()=>sessionStorage.removeItem("gokul-storefront-settings"));
    await page.goto(`${base}/delivery/check?location=1`);
    await page.getByRole("button",{name:/Home House 10 Main Road/}).click();
    await page.getByRole("button",{name:"Use this location"}).click();
    await page.waitForURL("**/menu");
    await page.locator("#gokul-product-101").waitFor();
    assert.equal(await page.getByText(/No items can be delivered at this time/).count(),0);
    deferLocationMenu=false;
    await fulfilment.getByRole("link",{name:"Schedule for later"}).click();
    await page.getByRole("button",{name:"Today",exact:true}).waitFor();
    assert.equal(await page.getByRole("button",{name:"Tomorrow",exact:true}).count(),0);
    assert.equal(await page.getByLabel("Delivery date (IST)").getAttribute("max"),today);
    // A first-time customer confirms a destination, schedules, then verifies their phone in checkout.
    // Capacity contention must be visible and retry without losing their address.
    plannedDeliveryProduction=true;
    onlyAlternateCovered=false;
    nextAsapWindow=false;
    customerSignedIn=false;
    await page.evaluate(({branch,product})=>{
        localStorage.setItem("gokul-selected-branch",JSON.stringify(branch));
        localStorage.setItem("gokul-cart",JSON.stringify({branchId:branch.id,items:[{product,quantity:1}]}));
        sessionStorage.removeItem("gokul-storefront-settings");
    },{branch,product});
    await page.goto(`${base}/delivery/check?location=1`);
    await chooseLocation();
    await confirmPin.click();
    await page.getByLabel("House, street or landmark").fill("Guest House 42");
    await page.getByLabel("Locality or neighbourhood").fill("Main Road");
    await page.getByLabel("Six-digit PIN code").fill("226001");
    locationThrottleResponses=2;
    let unblockLocation;
    heldLocationCheck=new Promise(resolve=>{unblockLocation=resolve;});
    const beforeThrottle=locationChecks;
    await page.getByRole("button",{name:"Use this location"}).click();
    const checkingLocation=page.getByRole("button",{name:"Checking delivery availability…"});
    await checkingLocation.waitFor();
    assert.equal(await checkingLocation.isDisabled(),true);
    assert.equal(await checkingLocation.getAttribute("aria-busy"),"true");
    await page.getByRole("status").filter({hasText:"Checking delivery availability for your address"}).waitFor();
    await page.waitForFunction(()=>document.querySelector('button[aria-busy="true"]')?.disabled);
    // The third request is held so that the busy state can be checked independent of server speed.
    await new Promise((resolve,reject)=>{
        const started=Date.now();
        const timer=setInterval(()=>{if(locationChecks>=beforeThrottle+3){clearInterval(timer);resolve();}else if(Date.now()-started>8000){clearInterval(timer);reject(new Error("Location retry did not reach the third attempt"));}},50);
    });
    unblockLocation();
    await page.waitForURL("**/menu");
    await fulfilment.getByRole("link",{name:"Schedule for later"}).click();
    await page.getByLabel("Delivery date (IST)").fill(futureDeliveryDate);
    await page.getByLabel("Preferred arrival time (IST)").fill("18:30");
    await page.getByRole("button",{name:"Show menu"}).click();
    await fulfilment.getByText(futureDeliveryDate+" · 18:30 IST",{exact:true}).waitFor();
    await page.locator('a[data-ordering-target="cart"][href="/delivery/check"]').click();
    await page.getByRole("button",{name:"Verify with SMS"}).waitFor();
    const newPrice=page.waitForRequest(r=>new URL(r.url()).pathname==="/api/storefront/delivery/accepted-quote");
    await page.getByRole("button",{name:"Verify with SMS"}).click();
    await page.waitForFunction(()=>!!window.__testDeliveryOtp);
    await setVisibility("hidden");
    await setVisibility("visible");
    await page.evaluate(()=>window.__testDeliveryOtp.success({accessToken:"synthetic-delivery-otp"}));
    const promotedPrice=(await newPrice).postDataJSON();
    assert.equal(otpExchanges,1);
    assert.equal(promotedPrice.addressLine,"Guest House 42");
    assert.equal(promotedPrice.quote.serviceDate,futureDeliveryDate);
    assert.equal(promotedPrice.quote.preferredArrival,"18:30");
    assert.equal(promotedPrice.quote.latitude,26.85);
    await page.getByRole("button",{name:"Confirm address & pay"}).waitFor();
    await page.getByRole("button",{name:"Edit",exact:true}).click();
    assert.equal(await page.locator("#delivery-phone").evaluate(input=>input.readOnly),true,"verified phone is immutable even with guest checkout enabled");
    assert.equal(await page.locator("#delivery-address").count(),0,"contact editing cannot change a confirmed destination");
    await page.getByRole("link",{name:"Edit delivery address"}).waitFor();
    await page.getByRole("button",{name:"Save details"}).click();
    await page.getByRole("link",{name:"Back to menu"}).click();
    await fulfilment.getByText(futureDeliveryDate+" · 18:30 IST",{exact:true}).waitFor();
    // An unrelated later account switch must still clear the previous account's promoted address.
    customerPhone="+919000000001";
    await page.evaluate(()=>window.dispatchEvent(new Event("gokul-customer-identity-changed")));
    await fulfilment.getByRole("link",{name:"Delivery",exact:true}).waitFor();
    assert.equal(await fulfilment.getByText("Main Road",{exact:true}).count(),0);
    // A newly saved address must retain its pin/text binding even if coverage fails.
    customerPhone="+919876543210";
    locationCovered=false;
    await page.goto(`${base}/delivery/check?location=1`);
    await page.getByRole("button",{name:/Home House 10 Main Road/}).waitFor();
    await page.getByRole("button",{name:"Add new address",exact:true}).click();
    await chooseLocation();
    await confirmCurrentPin();
    await page.getByLabel("House, street or landmark").fill("New regression address");
    await page.getByLabel("Locality or neighbourhood").fill("Main Road");
    await page.getByLabel("Six-digit PIN code").fill("226001");
    await page.getByLabel("Save for next time (optional)").fill("Regression home");
    const savePostsBefore=newAddressPosts;
    const useLocationButton=page.getByRole("button",{name:"Use this location"});
    await useLocationButton.click();
    await page.getByText("Delivery is not available at this address. Choose another location or pickup.").waitFor();
    assert.equal(newAddressPosts,savePostsBefore+1);
    await page.getByRole("button",{name:"Edit details",exact:true}).click();
    const zip=page.getByLabel("Six-digit PIN code");
    await zip.fill("");
    assert.equal(await useLocationButton.isDisabled(),true);
    await page.getByRole("button",{name:"Review map pin",exact:true}).click();
    await confirmCurrentPin();
    await zip.fill("226001");
    assert.equal(await useLocationButton.isDisabled(),true,"filling a previously cleared PIN requires reconfirmation even after an incomplete confirmation");
    await page.getByRole("button",{name:"Review map pin",exact:true}).click();
    await confirmCurrentPin();
    await page.getByLabel("House, street or landmark").fill("Edited regression address");
    assert.equal(await useLocationButton.isDisabled(),true,"a failed coverage check must not erase the confirmed address baseline");
    await page.getByRole("button",{name:"Review map pin",exact:true}).click();
    await confirmCurrentPin();
    locationCovered=true;
    await useLocationButton.click();
    await page.waitForURL("**/menu");
    await context.close();
    console.log("Sprint 2 delivery, verification recovery, acceptance retry, branch isolation, cross-tab logout and GPS confirmation races passed");
} finally {
    await browser.close();
}
