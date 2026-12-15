const test=require("node:test"),assert=require("node:assert/strict"),fs=require("node:fs"),vm=require("node:vm"),ts=require("typescript");
const source=fs.readFileSync("app/checkout/payment/[orderNumber]/page.tsx","utf8");
const ast=ts.createSourceFile("payment.tsx",source,ts.ScriptTarget.Latest,true,ts.ScriptKind.TSX);
const defs={};
function visit(node){
 if(ts.isVariableDeclaration(node)&&["checkoutCurrent","paymentActionCurrent","persistPayment"].includes(node.name.getText(ast)))defs[node.name.getText(ast)]=node.initializer.getText(ast);
 ts.forEachChild(node,visit);
}
visit(ast);
function fixture(){
 const storage=new Map([["gokul-customer-identity-revision","a"]]);
 const window={localStorage:{getItem:k=>storage.get(k)??null,setItem:(k,v)=>storage.set(k,v),removeItem:k=>storage.delete(k)},dispatchEvent(){}};
 const base={window,Event:class{},console};
 function load(file,mocks={}){const exports={};vm.runInNewContext(ts.transpileModule(fs.readFileSync(file,"utf8"),{compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022}}).outputText,{...base,exports,require:n=>mocks[n]??{}});return exports;}
 const orders=load("lib/pendingOrderStorage.ts"),payments=load("lib/pendingPaymentStorage.ts");
 const marker=(n,id,status="PENDING",fingerprint="OLD")=>({paymentId:id,orderNumber:n,provider:"PHONEPE",paymentStatus:status,amount:100,currency:"INR",expiresAt:"2030-01-01",cartFingerprint:fingerprint});
 let cleared=false,shown;
 const recovery=load("lib/paidCartRecovery.ts",{
  "@/lib/checkoutStorage":{clearPickupSlot(){}},
  "@/lib/menuPickupMode":{releaseCompletedMenuPickup:()=>false},
  "@/lib/cartFingerprint":{createCartFingerprint:()=> "NEW-CART"},
  "@/lib/cartStorage":{clearStoredCart:()=>{cleared=true},getCartSnapshot:()=>JSON.stringify({cartRevision:"NEW-INSTANCE"}),getCartRevision:s=>JSON.parse(s).cartRevision,parseCart:()=>({branchId:1,items:[{productId:99}]})},
  "@/lib/pendingOrderStorage":orders,"@/lib/pendingPaymentStorage":payments});
 function mount(){
  const env={...base,...orders,...payments,exports:{},accountCurrent:()=>storage.get("gokul-customer-identity-revision")==="a",accountGeneration:{current:"a"},orderNumber:"A",originalPaymentSnapshot:{current:payments.getPendingPaymentSnapshot()},useCallback:f=>f,initializedPaymentRef:{current:null},setPayment:p=>shown=p};
  vm.runInNewContext(ts.transpileModule("const checkoutCurrent="+defs.checkoutCurrent+";exports.action="+defs.paymentActionCurrent+";exports.persist="+defs.persistPayment,{compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022}}).outputText,env);
  return env.exports;
 }
 return {storage,orders,payments,marker,recovery,mount,get cleared(){return cleared},get shown(){return shown}};
}
test("historical PAID response without original cart ownership cannot erase the new cart",()=>{
 const f=fixture(),p=f.mount();p.persist(f.marker("A",1,"PAID"));
 assert.equal(f.payments.parsePendingPayment(f.payments.getPendingPaymentSnapshot()).cartFingerprint,"");
 assert.equal(f.recovery.reconcilePaidCart("A",{orderNumber:"A",paymentStatus:"PAID",branchId:1,pickupSlotId:20}),false);
 assert.equal(f.cleared,false);
});
test("existing historical payment retains its original fingerprint, never today's cart",()=>{
 const f=fixture();f.payments.savePendingPayment(f.marker("A",1));const p=f.mount();p.persist(f.marker("A",1,"PAID"));
 assert.equal(f.payments.parsePendingPayment(f.payments.getPendingPaymentSnapshot()).cartFingerprint,"OLD");
 assert.equal(f.recovery.reconcilePaidCart("A",{orderNumber:"A",paymentStatus:"PAID",branchId:1,pickupSlotId:20}),false);
 assert.equal(f.cleared,false);
});
for(const status of ["FAILED","EXPIRED","REFUNDED","PENDING"])test("read and refresh historical A without overwriting B "+status,()=>{
 const f=fixture();f.payments.savePendingPayment(f.marker("B",2,status,"B"));const p=f.mount();const before=f.payments.getPendingPaymentSnapshot();
 p.persist(f.marker("A",1,"PENDING"));
 assert.equal(f.shown.orderNumber,"A");
 assert.equal(f.payments.getPendingPaymentSnapshot(),before);
 assert.equal(p.action(1),status!=="PENDING");
});
test("account switch suppresses stale historical data and storage writes",()=>{
 const f=fixture(),p=f.mount();f.storage.set("gokul-customer-identity-revision","b");
 f.payments.savePendingPayment(f.marker("B",2));const before=f.payments.getPendingPaymentSnapshot();p.persist(f.marker("A",1,"PAID"));
 assert.equal(f.shown,undefined);assert.equal(f.payments.getPendingPaymentSnapshot(),before);assert.equal(p.action(1),false);
});

test("equal contents from a new cart instance are not cleared by historical payment",()=>{
 const f=fixture();f.payments.savePendingPayment({...f.marker("A",1,"PAID","NEW-CART"),cartRevision:"OLD-INSTANCE"});
 f.mount().persist(f.marker("A",1,"PAID","NEW-CART"));
 assert.equal(f.recovery.reconcilePaidCart("A",{orderNumber:"A",paymentStatus:"PAID",branchId:1,pickupSlotId:20}),false);
 assert.equal(f.cleared,false);
});
test("matching original cart instance can still be cleared",()=>{
 const f=fixture();f.payments.savePendingPayment({...f.marker("A",1,"PAID","NEW-CART"),cartRevision:"NEW-INSTANCE"});
 f.mount().persist(f.marker("A",1,"PAID","NEW-CART"));
 assert.equal(f.recovery.reconcilePaidCart("A",{orderNumber:"A",paymentStatus:"PAID",branchId:1,pickupSlotId:20}),true);
 assert.equal(f.cleared,true);
});
