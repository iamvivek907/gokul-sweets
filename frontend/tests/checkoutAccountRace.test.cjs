const test=require("node:test"),assert=require("node:assert/strict"),fs=require("node:fs"),vm=require("node:vm"),ts=require("typescript");
const source=fs.readFileSync("app/checkout/payment/[orderNumber]/page.tsx","utf8");
const ast=ts.createSourceFile("payment.tsx",source,ts.ScriptTarget.Latest,true,ts.ScriptKind.TSX);
let cancel;
function visit(node){
 if(ts.isFunctionDeclaration(node)&&node.name?.text==="cancelCheckout")cancel=node.getText(ast);
 ts.forEachChild(node,visit);
}
visit(ast);assert.ok(cancel);
function fixture(changeAt){
 const storage=new Map(),events=[];
 const localStorage={getItem:k=>storage.get(k)??null,setItem:(k,v)=>storage.set(k,v),removeItem:k=>storage.delete(k)};
 const window={localStorage,dispatchEvent(){},matchMedia:()=>({matches:false})};
 function load(file){const exports={};vm.runInNewContext(ts.transpileModule(fs.readFileSync(file,"utf8"),{compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022}}).outputText,{exports,window,Event:class{}});return exports;}
 const orders=load("lib/pendingOrderStorage.ts"),payments=load("lib/pendingPaymentStorage.ts");
 const order=(n,id)=>({orderId:id,orderNumber:n,orderStatus:"PENDING_PAYMENT",branchId:1,pickupSlotId:2,totalAmount:100,reservationExpiresAt:"2030-01-01",createdAt:"2026-12-14",cartFingerprint:n});
 const payment=(n,id)=>({paymentId:id,orderNumber:n,provider:"PHONEPE",paymentStatus:"PENDING",amount:100,currency:"INR",expiresAt:"2030-01-01",cartFingerprint:n});
 const seed=(generation,n,id)=>{storage.set("gokul-customer-identity-revision",generation);orders.savePendingOrder(order(n,id));payments.savePendingPayment(payment(n,id));};
 seed("a","A",1);let calls=0;
 const switchAccount=()=>seed("b","B",2);
 const env={exports:{},orderNumber:"A",accountGeneration:{current:"a"},payment:payment("A",1),checkoutCurrent:id=>orders.isPendingOrderCurrent("a","A")&&payments.isPendingPaymentCurrent("a","A",id),cancellationRunning:{current:false},paymentLaunchRunning:{current:false},openingPayment:false,refreshing:false,setCancelling(){},setError(){},AbortSignal,localStorage,window,
 getCustomerOrder:async()=>{if(changeAt==="lookup")switchAccount();return {fulfillmentType:"PICKUP"};},
 cancelPaymentCheckout:async()=>{calls++;if(changeAt==="cancel")switchAccount();return {...payment("A",1),paymentStatus:"EXPIRED"};},
 applyPaymentResult:()=>events.push("apply"),clearPendingPayment:payments.clearPendingPayment,clearPendingOrder:orders.clearPendingOrder,clearPaymentGatewayVisit:()=>events.push("gateway"),router:{replace:()=>events.push("navigate")}};
 env.accountCurrent=()=>storage.get("gokul-customer-identity-revision")==="a";env.paymentActionCurrent=env.checkoutCurrent;
 vm.runInNewContext(ts.transpileModule("export "+cancel,{compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022}}).outputText,env);
 return {run:env.exports.cancelCheckout,orders,payments,events,get calls(){return calls}};
}
for(const step of ["lookup","cancel"])test("payment cancellation ignores account switch during "+step,async()=>{
 const f=fixture(step);await f.run();
 assert.equal(f.calls,step==="lookup"?0:1);assert.deepEqual(f.events,[]);
 assert.equal(f.orders.parsePendingOrder(f.orders.getPendingOrderSnapshot()).orderNumber,"B");
 assert.equal(f.payments.parsePendingPayment(f.payments.getPendingPaymentSnapshot()).paymentId,2);
});
test("current account cancellation still clears its own checkout and navigates",async()=>{
 const f=fixture();await f.run();assert.equal(f.calls,1);assert.deepEqual(f.events,["apply","gateway","navigate"]);
 assert.equal(f.orders.getPendingOrderSnapshot(),"");assert.equal(f.payments.getPendingPaymentSnapshot(),"");
});
