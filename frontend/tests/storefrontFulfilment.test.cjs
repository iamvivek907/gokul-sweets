const {test} = require('node:test');
const assert = require('node:assert/strict');
const ts = require('typescript'), fs = require('node:fs'), vm = require('node:vm');
const exportsObject = {};
vm.runInNewContext(ts.transpileModule(fs.readFileSync('lib/storefrontFulfilment.ts','utf8'), {compilerOptions:{module:ts.ModuleKind.CommonJS}}).outputText,{exports:exportsObject});
const {modernDeliveryEnabled, storefrontFulfilment, savedDeliveryPoint} = exportsObject;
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
