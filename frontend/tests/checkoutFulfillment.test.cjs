const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const vm = require("node:vm");
const ts = require("typescript");

function checkout() {
    let pending = null, delivery = null;
    const storage = new Map();
    const exports = {};
    vm.runInNewContext(ts.transpileModule(fs.readFileSync("lib/checkoutFulfillment.ts", "utf8"), {
        compilerOptions: {module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022}
    }).outputText, {
        exports,
        require: name => name.includes("deliveryCheckoutAttempt")
            ? {readDeliveryCheckoutAttempt: () => delivery}
            : {getPendingOrderSnapshot: () => pending, parsePendingOrder: value => value},
        sessionStorage: {getItem: key => storage.get(key) ?? null}
    });
    return {api: exports, storage, pending: value => pending = value, delivery: value => delivery = value};
}

test("fulfilment changes preserve the unresolved reservation and payment", () => {
    const {api, storage, pending, delivery} = checkout();
    assert.equal(api.checkoutConflict("pickup"), null);
    assert.equal(api.checkoutConflict("delivery"), null);
    const saved = {key: "original", request: {branchId: 1}, expected: 250};
    storage.set(api.mobilePickupAttemptKey, JSON.stringify(saved));
    assert.equal(api.readPickupAttempt().key, "original");
    assert.match(api.checkoutConflict("delivery"), /previous checkout/);
    assert.equal(api.checkoutConflict("pickup"), null);
    storage.delete(api.mobilePickupAttemptKey);
    delivery({idempotencyKey: "delivery"});
    assert.match(api.checkoutConflict("pickup"), /previous delivery/);
    assert.equal(api.checkoutConflict("delivery"), null);
    pending({orderNumber: "GOKUL-1"});
    for (const mode of ["delivery", "pickup"]) assert.match(api.checkoutConflict(mode), /Resume the payment/);
});

test("unusable saved attempt cannot create a recovery draft", () => {
    const {api, storage} = checkout();
    storage.set(api.mobilePickupAttemptKey, "invalid");
    assert.equal(api.readPickupAttempt(), null);
});
