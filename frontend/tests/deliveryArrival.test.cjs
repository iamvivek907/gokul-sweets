const {test}=require('node:test');
const assert=require('node:assert/strict');
const ts=require('typescript'),fs=require('node:fs'),vm=require('node:vm');
const exportsObject={};
vm.runInNewContext(ts.transpileModule(fs.readFileSync('lib/deliveryArrival.ts','utf8'),
 {compilerOptions:{module:ts.ModuleKind.CommonJS}}).outputText,{exports:exportsObject});
const {chooseDeliveryWindow,arrivalPreferenceIsFuture}=exportsObject;
const windows=[{id:2,serviceDate:'2026-12-23',startsAt:'12:00:00',endsAt:'13:00:00'},
 {id:1,serviceDate:'2026-12-23',startsAt:'11:00:00',endsAt:'12:00:00'}];
test('ASAP picks earliest eligible capacity without mutating quote',()=>{
 assert.equal(chooseDeliveryWindow(windows).id,1);
 assert.equal(windows[0].id,2);
 assert.equal(chooseDeliveryWindow([]),undefined);
});
test('scheduled arrival selects only a matching half-open window, never a later date',()=>{
 const pref={date:'2026-12-23',time:'12:00',branchId:1};
 assert.equal(chooseDeliveryWindow(windows,pref).id,2);
 assert.equal(chooseDeliveryWindow(windows,{...pref,time:'13:00'}),undefined);
 assert.equal(chooseDeliveryWindow(windows,{...pref,date:'2026-12-24'}),undefined);
});
test('scheduled arrival expires at the IST instant',()=>{
 const pref={date:'2026-12-23',time:'12:00',branchId:1};
 assert.equal(arrivalPreferenceIsFuture(pref,new Date('2026-12-23T06:29:59Z')),true);
 assert.equal(arrivalPreferenceIsFuture(pref,new Date('2026-12-23T06:30:00Z')),false);
});
test('preferred time inside capacity is rejected before the server-calculated earliest arrival',()=>{
 const revised=[{...windows[0],earliestArrivalAt:'2026-12-23T12:42:01'}];
 const pref={date:'2026-12-23',time:'12:42',branchId:1};
 assert.equal(chooseDeliveryWindow(revised,pref),undefined);
 assert.equal(chooseDeliveryWindow(revised,{...pref,time:'12:43'}).id,2);
 assert.match(exportsObject.formatArrivalWindow(revised[0]),/12:43/);
});

test('today scheduling never defaults to a past noon; next-day default remains editable',()=>{
 const {suggestedDeliveryTime}=exportsObject;
 assert.equal(suggestedDeliveryTime("2026-12-28",new Date("2026-12-28T09:24:00Z")),"15:00");
 assert.equal(suggestedDeliveryTime("2026-12-28",new Date("2026-12-28T18:15:00Z")),"");
 assert.equal(suggestedDeliveryTime("2026-12-29",new Date("2026-12-28T18:15:00Z")),"12:00");
});

test('price revalidation replaces the only visible arrival and expiration hides it',()=>{
 const {displayedDeliveryArrival,deliveryRecoveryRequired}=exportsObject;
 const original={...windows[0],earliestArrivalAt:'2026-12-23T12:15:00'};
 const confirmed={windowId:original.id,serviceDate:original.serviceDate,startsAt:original.startsAt,endsAt:'12:40:00',earliestArrivalAt:'2026-12-23T12:25:00',expiresAt:'2026-12-23T12:20:00'};
 assert.equal(displayedDeliveryArrival(original,confirmed,true).earliestArrivalAt,confirmed.earliestArrivalAt);
 assert.equal(displayedDeliveryArrival(original,confirmed,true).endsAt,'12:40:00');
 assert.equal(displayedDeliveryArrival(original,confirmed,true).paymentDeadline,confirmed.expiresAt);
 assert.equal(displayedDeliveryArrival(original,{...confirmed,windowId:999},true),undefined);
 assert.equal(original.earliestArrivalAt,'2026-12-23T12:15:00');
 assert.equal(displayedDeliveryArrival(original,confirmed,false),undefined);
 assert.equal(deliveryRecoveryRequired(true,false,false),true,'expired preference needs recovery without a quote');
 assert.equal(deliveryRecoveryRequired(false,true,false),true,'unmatched preference needs recovery even with windows');
 assert.equal(deliveryRecoveryRequired(false,true,true),false);
});

test('ASAP deadline expires at the end instant in IST, independent of browser timezone',()=>{
 const {deliveryWindowDeadline,deliveryWindowIsFuture}=exportsObject;
 const window=windows[0],deadline=Date.parse('2026-12-23T07:30:00Z');
 assert.equal(deliveryWindowDeadline(window),deadline);
 assert.equal(deliveryWindowIsFuture(window,deadline-1),true);
 assert.equal(deliveryWindowIsFuture(window,deadline),false);
 assert.equal(deliveryWindowIsFuture({...window,endsAt:'13:00'},deadline),false);
});
test('explicit price rejections give actionable copy while legacy and successful quotes remain compatible',()=>{
 const {deliveryPriceRejection}=exportsObject;
 assert.match(deliveryPriceRejection('MINIMUM_NOT_MET',500),/₹500 minimum/);
 assert.match(deliveryPriceRejection('CART_CHANGED'),/Review your cart/);
 assert.match(deliveryPriceRejection('DELIVERY_UNAVAILABLE'),/switch to pickup/);
 assert.equal(deliveryPriceRejection('AVAILABLE'),'');
 assert.equal(deliveryPriceRejection(undefined),'');
});

test('server payment cutoff takes precedence over delivery window end and malformed cutoff fails closed',()=>{
 const {deliveryWindowDeadline,deliveryWindowIsFuture}=exportsObject;
 const window={...windows[0],paymentDeadline:"2026-12-23T12:15:00"};
 const deadline=Date.parse("2026-12-23T06:45:00Z");
 assert.equal(deliveryWindowDeadline(window),deadline);
 assert.equal(deliveryWindowIsFuture(window,deadline-1),true);
 assert.equal(deliveryWindowIsFuture(window,deadline),false);
 assert.equal(deliveryWindowIsFuture({...window,paymentDeadline:"invalid"},deadline),false);
});

test('delivery date range honours independent planned-delivery flag without changing pickup days',()=>{
 const {deliverySchedulingDays}=exportsObject;
 assert.equal(deliverySchedulingDays({futureOrderingDays:30,plannedDeliveryProduction:false}),0);
 assert.equal(deliverySchedulingDays({futureOrderingDays:45,plannedDeliveryProduction:true}),30);
 assert.equal(deliverySchedulingDays({futureOrderingDays:7,plannedDeliveryProduction:true}),7);
 assert.equal(deliverySchedulingDays({futureOrderingDays:7}),7,'older backend compatibility');
});

test('signed price cannot extend the earlier capacity payment initiation deadline',()=>{
 const {displayedDeliveryArrival,deliveryWindowIsFuture}=exportsObject;
 const original={...windows[0],paymentDeadline:'2026-12-23T12:11:40'};
 const confirmed={windowId:original.id,serviceDate:original.serviceDate,startsAt:original.startsAt,endsAt:original.endsAt,expiresAt:'2026-12-23T06:46:00Z'};
 const now=Date.parse('2026-12-23T06:43:00Z');
 assert.equal(deliveryWindowIsFuture(original,now),false);
 assert.equal(deliveryWindowIsFuture(displayedDeliveryArrival(original,confirmed,true),now),false);
 assert.equal(deliveryWindowIsFuture(displayedDeliveryArrival(original,{...confirmed,expiresAt:'2026-12-23T06:40:00Z'},true),now),false);
});

test('changing a delivery address retains the date and time only within the same account',()=>{
 const {rebindDeliveryPreference}=exportsObject;
 const previous={owner:'+919999999999',arrivalPreference:{branchId:1,date:'2026-12-30',time:'18:30'}};
 assert.deepEqual({...rebindDeliveryPreference(previous,previous.owner,2)},{branchId:2,date:'2026-12-30',time:'18:30'});
 assert.equal(rebindDeliveryPreference(previous,'+918888888888',2),undefined);
 assert.equal(rebindDeliveryPreference(previous,previous.owner,undefined),undefined);
});

test('a stale payment deadline cannot authorize schedule or cart changes',()=>{
 const quote={provisionalWindows:windows,paymentDeadlines:{1:'2026-12-23T10:30:00',2:'2026-12-23T11:30:00'}};
 const now=Date.parse('2026-12-23T05:00:00Z');
 assert.equal(exportsObject.chooseLiveDeliveryWindow(quote,undefined,now).id,2);
 assert.equal(exportsObject.chooseLiveDeliveryWindow(quote,{date:'2026-12-23',time:'11:15',branchId:1},now),undefined);
});
