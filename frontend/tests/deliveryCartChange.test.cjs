const {test}=require('node:test');
const assert=require('node:assert/strict');
const ts=require('typescript'),fs=require('node:fs'),vm=require('node:vm');
const result={};
vm.runInNewContext(ts.transpileModule(fs.readFileSync('lib/deliveryCartChange.ts','utf8'),
 {compilerOptions:{module:ts.ModuleKind.CommonJS}}).outputText,{exports:result});
const {prospectiveDeliveryCart}=result;
const weighted={id:1,saleMode:'WEIGHT',minimumWeightGrams:250,weightStepGrams:50};
const unit={id:2,saleMode:'UNIT'};
const cart={branchId:1,items:[{product:weighted,quantity:1,weightGrams:250},{product:unit,quantity:2,weightGrams:null}]};
test('delivery weighted increments use current catalogue step and commit exactly the checked weight',()=>{
 const next=prospectiveDeliveryCart(cart,1,{...weighted,weightStepGrams:100},undefined,true);
 assert.equal(next.items[0].weightGrams,350);
 assert.equal(next.items[0].product.weightStepGrams,100);
 assert.equal(cart.items[0].weightGrams,250);
 assert.equal(next.items[1],cart.items[1]);
});
test('delivery weight edit replaces the portion and unit additions increment actual quantity',()=>{
 assert.equal(prospectiveDeliveryCart(cart,1,weighted,500).items[0].weightGrams,500);
 assert.equal(prospectiveDeliveryCart(cart,1,unit).items[1].quantity,3);
 assert.equal(prospectiveDeliveryCart(cart,1,weighted,100),undefined);
});
test('branch replacement does not carry old branch lines and increment cannot migrate a cart',()=>{
 const next=prospectiveDeliveryCart(cart,2,unit);
 assert.equal(next.branchId,2);assert.equal(next.items.length,1);assert.equal(next.items[0].quantity,1);
 assert.equal(prospectiveDeliveryCart(cart,2,unit,undefined,true),undefined);
 assert.equal(prospectiveDeliveryCart({...cart,meals:[{}]},1,unit),undefined);
});
