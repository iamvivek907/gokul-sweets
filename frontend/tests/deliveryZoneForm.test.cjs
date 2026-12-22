const {test}=require('node:test');
const assert=require('node:assert/strict');
const ts=require('typescript'),fs=require('node:fs'),vm=require('node:vm');
const exportsObject={};
vm.runInNewContext(ts.transpileModule(fs.readFileSync('lib/deliveryZoneForm.ts','utf8'),{compilerOptions:{module:ts.ModuleKind.CommonJS}}).outputText,{exports:exportsObject});
test('zone edits detect all configuration fields but ignore product ordering',()=>{
  const zone={locality:'Main Road',postalCode:'274406',opensAt:'09:00',closesAt:'19:00',active:true,riderPaused:false,productIds:[1,2]};
  assert.equal(exportsObject.zoneConfigurationChanged(zone,{...zone,productIds:[2,1]}),false);
  for(const [key,value] of Object.entries({locality:'Other',postalCode:'274407',opensAt:'10:00',closesAt:'20:00',active:false,riderPaused:true,productIds:[1]}))
    assert.equal(exportsObject.zoneConfigurationChanged(zone,{...zone,[key]:value}),true,key);
});
