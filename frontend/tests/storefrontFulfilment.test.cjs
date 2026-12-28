const {test} = require('node:test');
const assert = require('node:assert/strict');
const ts = require('typescript'), fs = require('node:fs'), vm = require('node:vm');
const exportsObject = {};
vm.runInNewContext(ts.transpileModule(fs.readFileSync('lib/storefrontFulfilment.ts','utf8'), {compilerOptions:{module:ts.ModuleKind.CommonJS}}).outputText,{exports:exportsObject});
const {modernDeliveryEnabled, storefrontFulfilment, savedDeliveryPoint, deliveryScheduleIsFuture} = exportsObject;
const enabled = {futuristicStorefrontV2:true,deliveryLocalityCheck:true,deliveryAddressBoundaries:true,deliveryCheckout:true};
test('delivery presentation requires all delivery flags and an explicitly confirmed draft', () => {
  assert.equal(modernDeliveryEnabled(enabled),true);
  assert.equal(storefrontFulfilment(enabled,{}),'delivery');
  assert.equal(storefrontFulfilment(enabled,undefined),'pickup');
  for(const flag of Object.keys(enabled)) assert.equal(storefrontFulfilment({...enabled,[flag]:false},{}),'pickup');
  assert.equal(modernDeliveryEnabled({...enabled,futuristicStorefrontV2:false,checkoutExperienceV2:true}),true);
});
test('saved pin must contain finite coordinates in valid geographic ranges', () => {
  for(const point of [ {}, {latitude:NaN,longitude:0},{latitude:0,longitude:Infinity},{latitude:91,longitude:1},{latitude:0,longitude:-181},{latitude:'26',longitude:80} ]) assert.equal(savedDeliveryPoint(point),null);
  assert.equal(savedDeliveryPoint({latitude:26.85,longitude:80.94}).longitude,80.94);
  assert.equal(savedDeliveryPoint({latitude:0,longitude:0}).latitude,0);
});

test('delivery mode survives a refresh without exposing an address; disabled features still use pickup', () => {
  assert.equal(storefrontFulfilment(enabled,undefined,true),'delivery');
  assert.equal(storefrontFulfilment({...enabled,deliveryCheckout:false},undefined,true),'pickup');
});
test('provisional delivery time expires at the start in IST', () => {
  const schedule={date:'2026-12-22',startsAt:'16:30:00'};
  const start=Date.parse('2026-12-22T16:30:00+05:30');
  assert.equal(deliveryScheduleIsFuture(schedule,start-1),true);
  assert.equal(deliveryScheduleIsFuture(schedule,start),false);
  assert.equal(deliveryScheduleIsFuture(schedule,start+1),false);
  assert.equal(deliveryScheduleIsFuture({...schedule,startsAt:'invalid'},start-1),false);
  assert.equal(deliveryScheduleIsFuture(undefined,start),false);
});

test('every modern cart destination preserves delivery mode without leaking a saved address',()=>{
 const {storefrontCartHref}=exportsObject;
 assert.equal(storefrontCartHref(enabled,{},true),"/delivery/check");
 assert.equal(storefrontCartHref(enabled,undefined,true),"/delivery/check?location=1");
 assert.equal(storefrontCartHref(enabled,undefined,false),"/cart");
 assert.equal(storefrontCartHref({...enabled,deliveryCheckout:false},{},true),"/cart");
});
