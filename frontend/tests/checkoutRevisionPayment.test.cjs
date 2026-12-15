const test=require("node:test"),assert=require("node:assert/strict"),fs=require("node:fs"),vm=require("node:vm"),ts=require("typescript");
const source=fs.readFileSync("app/checkout/payment/[orderNumber]/page.tsx","utf8");
const ast=ts.createSourceFile("payment.tsx",source,ts.ScriptTarget.Latest,true,ts.ScriptKind.TSX);
let init,pay;
function walk(n){
 if(ts.isArrowFunction(n)&&n.getText(ast).includes("return await createPayment({")&&n.getText(ast).includes("const backendOrder =")&&n.getText(ast).startsWith("async ()"))init=n.getText(ast);
 if(ts.isFunctionDeclaration(n)&&n.name?.text==="handlePayNow")pay=n.getText(ast);
 ts.forEachChild(n,walk);
}
walk(ast);assert.ok(init);assert.ok(pay);
const reviewed="2026-12-15T10:00:00",changed="2026-12-15T10:00:01";
class ApiError extends Error{constructor(message,status){super(message);this.status=status;}}
function fixture({revision=reviewed,race=false,recheck=false}={}){
 let marker={orderNumber:"A",cartFingerprint:"F",cartRevision:"cart-1",reviewedRevision:reviewed,orderStatus:"PENDING_PAYMENT",totalAmount:100,pickupSlotId:1,reservationRecheckRequired:recheck};
 const payment={paymentId:1,orderNumber:"A",paymentStatus:"PENDING",provider:"PHONEPE",amount:100,currency:"INR",expiresAt:"2030-01-01",paymentUrl:"https://test.invalid"};
 let calls=[],marked=0,route,launch=0,error;
 const backend={orderNumber:"A",orderStatus:"PENDING_PAYMENT",paymentStatus:recheck?"PENDING":null,totalAmount:100,pickupSlotId:1,updatedAt:revision,reservationExpiresAt:"2030-01-01"};
 const env={exports:{},ApiError,AbortSignal,accountCurrent:()=>true,checkoutCurrent:()=>true,paymentActionCurrent:()=>true,storedPayment:null,orderNumber:"A",pendingOrder:marker,pendingOrderSnapshot:JSON.stringify(marker),currentCartFingerprint:"F",accountGeneration:{current:"a"},getPaymentForOrder:async()=>({payment:null}),getCustomerOrder:async()=>backend,
 isPendingOrderCurrent:()=>true,getPendingOrderSnapshot:()=>JSON.stringify(marker),parsePendingOrder:JSON.parse,getCartSnapshot:()=>"cart",parseCart:()=>({items:[]}),createCartFingerprint:()=> "F",getCartRevision:()=>"cart-1",parseBusinessTimestamp:x=>new Date(x),deliveryOrder:false,
 createPayment:async request=>{calls.push(request);if(race)throw new ApiError("stale revision",409);return payment;},
 markReservationRecheck:()=>{marked++;marker={...marker,reservationRecheckRequired:true}},
 router:{replace:value=>route=value},payment,cancelling:false,cancellationRunning:{current:false},refreshing:false,paymentLaunchRunning:{current:false},
 getPaymentStatus:p=>p.paymentStatus,cartChanged:false,setError:value=>error=value,setOpeningPayment(){},paymentPollingV2:false,
 savePendingOrder:value=>marker=value,refreshKnownPayment:async()=>payment,applyPaymentResult(){},openPaymentCheckout:async()=>{launch++;return {kind:"updated",payment};},console};
 vm.runInNewContext(ts.transpileModule("exports.init="+init+";export "+pay,{compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022}}).outputText,env);
 return {run:env.exports.init,pay:env.exports.handlePayNow,get calls(){return calls},get marked(){return marked},get route(){return route},get launch(){return launch},get error(){return error},get marker(){return marker}};
}
test("already stale reviewed revision cannot create a same-price replacement payment",async()=>{
 const f=fixture({revision:changed});assert.equal(await f.run(),null);assert.equal(f.calls.length,0);assert.equal(f.marked,1);assert.match(f.route,/checkout\/offers/);
});
test("payment POST carries the previously reviewed server revision, not merely the order number",async()=>{
 const f=fixture();await f.run();assert.equal(f.calls[0].expectedUpdatedAt,reviewed);
});
test("409 from a concurrent change during the payment POST recovers without creating a fresh attempt",async()=>{
 const f=fixture({race:true});assert.equal(await f.run(),null);assert.equal(f.calls.length,1);assert.equal(f.calls[0].expectedUpdatedAt,reviewed);assert.equal(f.marked,1);
});
test("losing checkout edit cannot block an identical frozen pending payment",async()=>{
 const f=fixture({recheck:true});await f.pay();assert.equal(f.launch,1);assert.equal(f.marker.reservationRecheckRequired,false);
});
test("a changed frozen revision is not authorised by an unchanged total or cart",async()=>{
 const f=fixture({recheck:true,revision:changed});await f.pay();assert.equal(f.launch,0);assert.match(f.error,/Review the confirmed order/);assert.equal(f.marker.reservationRecheckRequired,true);
});
