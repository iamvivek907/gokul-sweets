import assert from "node:assert/strict";
import {createRequire} from "node:module";
import {randomUUID} from "node:crypto";

const {chromium} = createRequire(import.meta.url)(process.env.PLAYWRIGHT_MODULE ?? "playwright");
const base = process.env.BROWSER_BASE ?? "http://127.0.0.1:3311";
const browser = await chromium.launch({headless: true});
try {
    const context = await browser.newContext({viewport: {width: 390, height: 844}, isMobile: true, serviceWorkers: "block"});
    await context.addInitScript(() => localStorage.setItem("gokul-social-follow-popup-seen", "true"));
    const page = await context.newPage();
    const cases = new Map();
    const submissions = [];
    const url = `${base}/profile/support`;
    const path = "/api/customer/identity/support";
    await context.route("**/api/**", async route => {
        const request = route.request();
        const pathname = new URL(request.url()).pathname;
        if (pathname === "/api/storefront/features")
            return route.fulfill({json: {today: "2026-12-19", customerAccountHub: true, customerSupport: true}});
        if (pathname === "/api/storefront/customer-identity") return route.fulfill({json: {enabled: true}});
        if (pathname === "/api/customer/identity/me") return route.fulfill({json: {
            authenticated: true, phone: "+919876543210", checkoutScope: "customer-support-test", name: "Customer",
        }});
        if (pathname === path && request.method() === "POST") {
            const submitted = request.postDataJSON();
            submissions.push(submitted);
            if (!cases.has(submitted.requestKey)) cases.set(submitted.requestKey, {
                case: {reference: randomUUID(), creationRequestKey: submitted.requestKey,
                    category: submitted.category, orderNumber: null, state: "NEW", priority: "NORMAL",
                    version: 0, updatedAt: new Date().toISOString()},
                history: [{id: 1, action: "OPENED", message: submitted.message, recordedAt: new Date().toISOString()}],
            });
            if (submissions.length <= 2) return route.abort("failed");
            return route.fulfill({json: {reference: cases.get(submitted.requestKey).case.reference}});
        }
        if (pathname === path) return route.fulfill({json: [...cases.values()].map(item => item.case)});
        if (pathname.startsWith(`${path}/`)) {
            const item = [...cases.values()].find(value => `${path}/${value.case.reference}` === pathname);
            return item ? route.fulfill({json: item}) : route.fulfill({status: 404});
        }
        return route.fulfill({json: []});
    });

    const raise = page.getByRole("button", {name: "Raise an issue", exact: true});
    const send = page.getByRole("button", {name: "Send issue", exact: true});
    const failure = page.getByText("Could not confirm your case.", {exact: false});
    await page.goto(url);
    await page.getByRole("heading", {name: "My issues"}).waitFor();
    await page.locator(".gokul-mobile-launch").waitFor({state: "hidden"});
    await raise.click();
    await page.getByLabel("Tell us what happened").fill("Original concern");
    await send.click();
    await failure.waitFor();
    await send.click();
    await failure.waitFor();
    assert.equal(submissions.length, 2);
    assert.equal(submissions[0].requestKey, submissions[1].requestKey);
    assert.equal(cases.size, 1);

    await page.reload();
    await page.getByRole("link", {name: /Something else/}).click();
    await page.getByText("Original concern", {exact: true}).waitFor();
    await page.goto(url);
    await page.locator(".gokul-mobile-launch").waitFor({state: "hidden"});
    await raise.click();
    await page.getByLabel("Tell us what happened").fill("Another concern");
    await send.click();
    await page.getByText("Another concern", {exact: true}).waitFor();
    assert.equal(cases.size, 2);
    assert.notEqual(submissions[0].requestKey, submissions[2].requestKey);
    console.log("Support retries reuse the original case and a new complaint after history recovery creates another case.");
} finally {
    await browser.close();
}
