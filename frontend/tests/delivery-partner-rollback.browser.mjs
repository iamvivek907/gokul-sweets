import assert from "node:assert/strict";
import {createRequire} from "node:module";

const {chromium} = createRequire(import.meta.url)(process.env.PLAYWRIGHT_MODULE ?? "playwright");
const base = process.env.BROWSER_BASE ?? "http://127.0.0.1:3311";
const dispatch = "/api/admin/branches/1/delivery-dispatch";
const booking = {orderId: 17, key: "83c15ba5-f574-4dce-8d1c-c6daf6656b10",
    reference: "PARTNER-17", state: "COLLECTED"};
const headers = {
    "Access-Control-Allow-Origin": base,
    "Access-Control-Allow-Credentials": "true",
    "Access-Control-Allow-Methods": "GET,PUT,OPTIONS",
    "Access-Control-Allow-Headers": "content-type,x-staff-csrf",
    "Access-Control-Expose-Headers": "X-Staff-CSRF",
};
const browser = await chromium.launch({headless: true});
try {
    const page = await browser.newPage({viewport: {width: 390, height: 900}});
    let returned = false;
    let reprepare = false;
    await page.route("**/api/**", async route => {
        const request = route.request();
        const path = new URL(request.url()).pathname;
        if (request.method() === "OPTIONS") return route.fulfill({status: 204, headers});
        if (path === "/api/admin/auth/me") {
            return route.fulfill({headers: {...headers, "X-Staff-CSRF": "test-csrf"}, json: {
                staffId: 1, username: "supervisor", fullName: "Branch supervisor",
                roleName: "MANAGER", branchIds: [1],
                permissions: ["ORDER_VIEW", "BRANCH_MANAGE", "ORDER_CONFIRM_DELIVERY", "ORDER_DISPATCH_DELIVERY", "ORDER_START_PREPARATION"],
            }});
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
} finally {
    await browser.close();
}
