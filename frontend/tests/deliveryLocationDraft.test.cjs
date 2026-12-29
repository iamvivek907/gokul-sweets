const {test}=require('node:test');
const assert=require('node:assert/strict');
const ts=require('typescript'),fs=require('node:fs'),vm=require('node:vm');
const code=ts.transpileModule(fs.readFileSync('lib/deliveryLocationDraft.ts','utf8'),{compilerOptions:{module:ts.ModuleKind.CommonJS}}).outputText;
test('refresh retains ordering mode only; identity changes invalidate restored preferences',()=>{
  const storage=new Map();
  let identityChanged;
  const load=()=>{
    const exports={};
    vm.runInNewContext(code,{exports,window:{},sessionStorage:{getItem:k=>storage.get(k),setItem:(k,v)=>storage.set(k,v),removeItem:k=>storage.delete(k)},require:()=>({subscribeCustomerIdentityChanges:listener=>{identityChanged=listener;return ()=>{};}})});
    return exports;
  };
  const first=load();
  first.setDeliveryLocationDraft({owner:'customer',addressLine:'private',point:{latitude:26,longitude:80}});
  assert.deepEqual([...storage],[['gokul-delivery-mode','delivery']]);
  const second=load();
  second.subscribeDeliveryLocationDraft(()=>{});
  assert.equal(second.hasDeliveryModePreference(),true);
  assert.equal(second.getDeliveryLocationDraft(),undefined);
  identityChanged();
  assert.equal(second.hasDeliveryModePreference(),false);
  assert.equal(storage.size,0);
});

test('only explicit verified guest handoff can adopt an anonymous destination, without a reservation',()=>{
  const exports={};
  vm.runInNewContext(code,{exports,require:()=>({subscribeCustomerIdentityChanges:()=>()=>{}})});
  const guest={owner:undefined,addressLine:'House 4',locality:'Main Road',postalCode:'226001',
    point:{latitude:26.85,longitude:80.94},arrivalPreference:{date:'2026-12-30',time:'18:30',branchId:1},schedule:{windowId:5}};
  const adopt=exports.verifiedGuestDeliveryDraft;
  const result=adopt(guest,undefined,'+919876543210');
  assert.equal(result.owner,'+919876543210');
  assert.equal(result.addressLine,guest.addressLine);
  assert.equal(result.point,guest.point);
  assert.equal(result.arrivalPreference,guest.arrivalPreference);
  assert.equal(result.schedule,undefined);
  assert.equal(guest.owner,undefined);
  assert.equal(adopt({...guest,owner:'previous'},undefined,'new'),undefined);
  assert.equal(adopt(guest,'previous','new'),undefined);
  assert.equal(adopt(guest,null,'new'),undefined);
  assert.equal(adopt(guest,undefined,undefined),undefined);
});
