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
