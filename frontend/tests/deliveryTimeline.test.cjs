const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const vm = require("node:vm");
const ts = require("typescript");

const compiled = ts.transpileModule(fs.readFileSync("lib/deliveryTimeline.ts", "utf8"), {
    compilerOptions: {module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022},
}).outputText;
const api = {};
vm.runInNewContext(compiled, {exports: api});

const order = (orderStatus, branchAcceptanceStatus, paymentStatus = "PAID") =>
    ({fulfillmentType: "DELIVERY", orderStatus, branchAcceptanceStatus, paymentStatus});

test("verified payment, branch acceptance, ready, collection, and delivery are distinct", () => {
    for (const [snapshot, completed] of [
        [order("CONFIRMED", "PENDING"), 1],
        [order("CONFIRMED", "ACCEPTED"), 2],
        [order("READY_FOR_DELIVERY", "ACCEPTED"), 3],
        [order("OUT_FOR_DELIVERY", "ACCEPTED"), 4],
        [order("DELIVERED", "ACCEPTED"), 5],
    ]) assert.equal(api.deliveryTimeline(snapshot).filter(step => step.complete).length, completed);
});

test("stale reads cannot reverse customer milestones", () => {
    assert.equal(api.preservesDeliveryProgress(order("DELIVERED"), order("OUT_FOR_DELIVERY")), false);
    assert.equal(api.preservesDeliveryProgress(order("CANCELLED"), order("CONFIRMED")), false);
    assert.equal(api.preservesDeliveryProgress(order("CONFIRMED", "ACCEPTED"), order("CONFIRMED", "PENDING")), false);
    assert.equal(api.preservesDeliveryProgress(order("OUT_FOR_DELIVERY"), order("DELIVERED")), true);
    assert.equal(api.preservesDeliveryProgress(order("PENDING_PAYMENT", null, "PENDING"), order("PAYMENT_FAILED")), true);
});
