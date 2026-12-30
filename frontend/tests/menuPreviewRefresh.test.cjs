const test=require('node:test'),assert=require('node:assert/strict'),fs=require('node:fs'),vm=require('node:vm'),ts=require('typescript');
function moduleFor(path){const box={exports:{}};vm.runInNewContext(ts.transpileModule(fs.readFileSync(path,'utf8'),{compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022}}).outputText,box);return box.exports;}
test('stock invalidations coalesce until all active reads finish',()=>{let calls=0;const gate=moduleFor('lib/menuPreviewRefresh.ts').createMenuPreviewRefresh(()=>calls++),preview=gate.acquire(),finder=gate.acquire();for(let i=0;i<10;i++)gate.request();assert.equal(calls,0);preview();assert.equal(calls,0);finder();assert.equal(calls,1);finder();assert.equal(calls,1);gate.request();assert.equal(calls,2)});
test('context cleanup drops old queued invalidations and late completion is inert',()=>{let calls=0;const gate=moduleFor('lib/menuPreviewRefresh.ts').createMenuPreviewRefresh(()=>calls++),old=gate.acquire();gate.request();old(false);const current=gate.acquire();old();assert.equal(calls,0);current();assert.equal(calls,0);gate.request();assert.equal(calls,1)});
test('later pickup reopens temporal closures but preserves manual and missing-dependency closures',()=>{const available=moduleFor('lib/datedMenuAvailability.ts').datedMenuAvailable;for(const code of ['OUTSIDE_SERVICE','SERVICE_WINDOW'])assert.equal(available({available:false,catalogAvailable:true,serviceAvailability:{code}}),true);for(const code of ['SOLD_OUT','DEPENDENCY_UNAVAILABLE','CHECKING'])assert.equal(available({available:false,catalogAvailable:true,serviceAvailability:{code}}),false);assert.equal(available({available:false,catalogAvailable:true,serviceAvailability:{code:'DEPENDENCY_UNAVAILABLE',nextChangeAt:'2026-10-22T12:00:00Z'}}),true);assert.equal(available({available:false,catalogAvailable:false,serviceAvailability:{code:'OUTSIDE_SERVICE'}}),false);assert.equal(available({available:false,serviceAvailability:{code:'OUTSIDE_SERVICE'}}),false);assert.equal(available({available:true}),true)});

test('expired service decisions are blocked independently and keep their recovery metadata',()=>{
 const {blockExpiredMenuService}=moduleFor('lib/datedMenuAvailability.ts');
 const product=(id,nextChangeAt)=>({id,available:true,serviceAvailability:{
  available:true,code:'AVAILABLE',evaluatedAt:'2026-10-22T10:00:00Z',nextChangeAt,
  requestStartedMonotonic:100,receivedMonotonic:600
 }});
 const first=product(1,'2026-10-22T10:00:02Z'),second=product(2,'2026-10-22T10:00:05Z');
 const menu=[{products:[first,second]}];
 assert.equal(blockExpiredMenuService(menu,2099),menu);
 const partial=blockExpiredMenuService(menu,2100);
 assert.equal(partial[0].products[0].serviceAvailability.code,'CHECKING');
 assert.equal(partial[0].products[0].serviceAvailability.nextChangeAt,first.serviceAvailability.nextChangeAt);
 assert.equal(partial[0].products[1],second);
 assert.equal(blockExpiredMenuService(partial,5099),partial);
 const blocked=blockExpiredMenuService(partial,5100);
 assert.equal(blocked[0].products[1].available,false);
 assert.equal(blockExpiredMenuService(blocked,5500),blocked);
});

test('cutoffs crossed during a refresh share one follow-up only when the result is behind',async()=>{
 const {blockExpiredMenuService,menuServiceDeadline}=moduleFor('lib/datedMenuAvailability.ts');
 const source=ts.transpileModule(fs.readFileSync('hooks/useMenuServiceRefresh.ts','utf8'),{
  compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022}
 }).outputText;
 for(const outcome of ['failure','stale','fresh']){
  const timers=new Map(),reads=[],published=[];
  let now=0,notices=0,dispose,active=0,peak=0;
  const product=(id,cutoff)=>({id,available:true,serviceAvailability:{
   available:true,code:'AVAILABLE',nextChangeAt:new Date(cutoff).toISOString(),
   evaluatedAt:new Date(0).toISOString(),requestStartedMonotonic:0,receivedMonotonic:0
  }});
  let categories=[{products:[product(1,1000),product(2,2000),product(3,2500)]}];
  const surface={addEventListener(){},removeEventListener(){}};
  const box={
   exports:{},AbortController,AbortSignal,performance:{now:()=>now},
   navigator:{onLine:true},window:surface,document:{...surface,visibilityState:'visible'},
   setTimeout(fn,delay){const id=Symbol();timers.set(id,{at:now+delay,fn});return id;},
   clearTimeout:id=>timers.delete(id),setInterval:()=>0,clearInterval(){},
   require(path){
    if(path==='react')return {useLayoutEffect:fn=>{dispose=fn();},useRef:()=>({current:null})};
    if(path.endsWith('/datedMenuAvailability'))return {blockExpiredMenuService,menuServiceDeadline};
    if(path.endsWith('/availabilityApi'))return {MENU_READ_RETRY_DEADLINE_MS:17000,retryMenuRead:fn=>fn()};
    return {refreshMenuAvailability:()=>new Promise((resolve,reject)=>{
     active++;peak=Math.max(peak,active);
     reads.push({resolve:value=>{active--;resolve(value);},reject:()=>{active--;reject(Error('outage'));}});
    })};
   }
  };
  vm.runInNewContext(source,box);
  box.exports.useMenuServiceRefresh(1,categories,update=>{categories=update(categories);},value=>published.push(value),()=>notices++);
  const advance=time=>{now=time;for(const [id,timer] of [...timers])if(timer.at<=time){timers.delete(id);timer.fn();}};
  advance(1000);advance(2000);advance(2500);
  assert.equal(reads.length,1);
  assert.ok(categories[0].products.every(product=>!product.available));
  const result=observed=>[{products:[{...product(1,6000),serviceAvailability:{
   ...product(1,6000).serviceAvailability,evaluatedAt:new Date(observed).toISOString(),requestStartedMonotonic:now
  }}]}];
  if(outcome==='failure')reads[0].reject();
  else reads[0].resolve(result(outcome==='fresh'?2500:1200));
  await new Promise(resolve=>setImmediate(resolve));
  assert.equal(notices,0);
  assert.equal(reads.length,outcome==='fresh'?1:2);
  assert.equal(published.length,outcome==='fresh'?1:0);
  if(outcome!=='fresh'){
   reads[1].reject();
   await new Promise(resolve=>setImmediate(resolve));
   assert.equal(reads.length,2);
   assert.equal(notices,1);
  }
  assert.equal(peak,1);
  dispose();
  assert.equal(timers.size,0);
 }
});

test('delivery preview removes only expired dishes and preserves explicitly checked later delivery',()=>{
 const {deliveryVisibleProductIds}=moduleFor('lib/datedMenuAvailability.ts');
 const dish=(id,cutoff)=>({id,available:true,serviceAvailability:{
  evaluatedAt:'2026-10-22T10:00:00Z',nextChangeAt:cutoff,requestStartedMonotonic:100
 }});
 const items=[dish(1,'2026-10-22T10:00:02Z'),dish(2,'2026-10-22T10:00:05Z')];
 const ids=new Set([1,2]);
 assert.deepEqual(Array.from(deliveryVisibleProductIds(ids,items,false,2099)),[1,2]);
 assert.deepEqual(Array.from(deliveryVisibleProductIds(ids,items,false,2100)),[2]);
 assert.deepEqual(Array.from(deliveryVisibleProductIds(ids,items,false,5100)),[]);
 assert.deepEqual(Array.from(deliveryVisibleProductIds(ids,items,true,5100)),[1,2]);
});

test('four slow delivery preview batches finish despite the periodic refresh, then refresh once', async()=>{
 const source=ts.transpileModule(fs.readFileSync('hooks/useDeliveryMenuPreview.ts','utf8'),{
  compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022}
 }).outputText;
 const timers=new Map(),reads=[],hooks=[];
 let now=0,index=0,view,dirty=false;
 let location={locality:'Main Road',postalCode:'226001',point:{latitude:26.85,longitude:80.94}};
 let products=Array.from({length:200},(_,i)=>({id:i+1,available:true,saleMode:'UNIT'}));
 const equal=(a,b)=>a&&b&&a.length===b.length&&a.every((v,i)=>Object.is(v,b[i]));
 const fakeReact={
  useSyncExternalStore:()=>location,
  useState(initial){const i=index++;hooks[i]??={value:initial};return [hooks[i].value,value=>{
   const next=typeof value==='function'?value(hooks[i].value):value;
   if(!Object.is(next,hooks[i].value)){hooks[i].value=next;dirty=true;}
  }];},
  useMemo(fn,deps){const i=index++;if(!equal(hooks[i]?.deps,deps))hooks[i]={deps,value:fn()};return hooks[i].value;},
  useRef(initial){const i=index++;hooks[i]??={current:initial};return hooks[i];},
  useEffect(fn,deps){const i=index++;if(!equal(hooks[i]?.deps,deps)){hooks[i]?.cleanup?.();hooks[i]={deps,cleanup:fn()};}}
 };
 const schedule=(fn,delay,repeat=false)=>{const id=Symbol();timers.set(id,{at:now+delay,fn,delay,repeat});return id;};
 const cancel=id=>timers.delete(id);
 const window={setTimeout:(fn,delay)=>schedule(fn,delay),clearTimeout:cancel,
  setInterval:(fn,delay)=>schedule(fn,delay,true),clearInterval:cancel,addEventListener(){},removeEventListener(){}};
 class ApiError extends Error {constructor(status,retryAfterMs,code){super('temporarily unavailable');this.status=status;this.retryAfterMs=retryAfterMs;this.code=code;}}
 const retryBox={exports:{},AbortController,AbortSignal,DOMException,Date:class extends Date{static now(){return now;}},
  setTimeout:window.setTimeout,clearTimeout:window.clearTimeout,require:()=>({ApiError})};
 vm.runInNewContext(ts.transpileModule(fs.readFileSync('services/deliveryAvailabilityRead.ts','utf8'),{
  compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022}
 }).outputText,retryBox);
 const box={exports:{},AbortController,AbortSignal,Date:class extends Date{static now(){return now;}},
  performance:{now:()=>now},window,document:{visibilityState:'visible'},
  require(path){
   if(path==='react')return fakeReact;
   if(path.endsWith('/deliveryLocationDraft'))return {getDeliveryLocationDraft:()=>location,subscribeDeliveryLocationDraft(){}};
   if(path.endsWith('/deliveryArrival'))return moduleFor('lib/deliveryArrival.ts');
   if(path.endsWith('/datedMenuAvailability'))return moduleFor('lib/datedMenuAvailability.ts');
   if(path.endsWith('/menuPreviewRefresh'))return moduleFor('lib/menuPreviewRefresh.ts');
   if(path.endsWith('/businessTime'))return {businessDateOffset:()=> '2026-12-28'};
   if(path.endsWith('/deliveryAvailabilityRead'))return retryBox.exports;
   return {ApiError,apiClient:(_url,opts)=>new Promise((resolve,reject)=>reads.push({
    items:JSON.parse(opts.body).items, reject, signal:opts.signal,resolve:(partial)=>resolve(partial??{availableProductIds:JSON.parse(opts.body).items.map(item=>item.productId)})
   }))};
  }};
 vm.runInNewContext(source,box);
 const render=()=>{index=0;dirty=false;view=box.exports.useDeliveryMenuPreview(true,1,products);};
 const flush=async()=>{await new Promise(resolve=>setImmediate(resolve));if(dirty)render();};
 const advance=async at=>{now=at;for(const[id,t] of [...timers])if(t.at<=now){
  if(t.repeat)t.at+=t.delay;else timers.delete(id);t.fn();
 }await flush();};
 render();await advance(150);
 for(const at of [16150,32150,48150]){
  await advance(at);reads.at(-1).resolve();await flush();
 }
 assert.equal(reads.length,4);
 assert.equal(view.ids.size,150,"verified dishes appear before the entire catalogue finishes");
 assert.equal(view.complete,false);
 await advance(60000);
 assert.equal(reads[3].signal.aborted,false,'periodic refresh must not abort active catalogue read');
 assert.equal(view.pending,true);
 await advance(64150);reads[3].resolve();await flush();
 assert.equal(view.ids.size,200);assert.equal(view.pending,false);
 await advance(64300);assert.equal(reads.length,5,'only one queued refresh begins');
 assert.equal(view.ids.size,200,'valid previous result remains visible during refresh');
 const oldAllows=view.allows;
 reads[4].resolve({availableProductIds:[1],uncheckedProductIds:[2,3]});await flush();
 assert.equal(reads.length,6,"the server-deferred subset is retried");
 assert.equal(view.ids.has(1),true);
 assert.equal(view.ids.has(200),true,"still-fresh dishes survive partial background refresh");
 assert.equal(view.ids.has(4),false,"explicitly unavailable dishes disappear immediately");
 assert.equal(oldAllows(4),false,"an in-flight cart action cannot reuse a superseded result");
 assert.equal(view.complete,true,"all products still have a fresh decision");
 assert.equal(reads[5].items[0].productId,2);
 reads[5].reject(Error("network timeout"));await flush();
 assert.equal(view.error,false,"background failure is silent while every decision is still fresh");
 view.retry();await flush();await advance(64450);
 assert.equal(reads.length,7);
 assert.equal(reads[6].items[0].productId,2,"retry resumes the unfinished batch rather than starting with product 1");
 assert.equal(view.ids.has(200),true);
 reads[6].resolve({availableProductIds:reads[6].items.filter(item=>item.productId!==3).map(item=>item.productId)});await flush();
 assert.equal(view.ids.has(2),true);
 assert.equal(view.ids.has(3),false);
 const stale=reads[7];
 location={...location,point:{latitude:26.86,longitude:80.95}};
 render();await advance(64600);
 assert.equal(stale.signal.aborted,true);
 assert.equal(view.ids,null,"new address never inherits previous decisions");
 stale.resolve();await flush();
 assert.equal(view.ids,null,"late previous-address response is ignored");
 assert.equal(reads.at(-1).items[0].productId,1,"new address has a fresh sweep");
 reads.at(-1).resolve();await flush();
 assert.equal(view.ids.size,50);
 reads.at(-1).reject(Error("initial sweep interrupted"));await flush();
 assert.equal(view.error,true,"incomplete initial sweep offers retry");
 view.retry();await flush();await advance(64750);
 assert.equal(reads.at(-1).items[0].productId,51);
 assert.equal(view.ids.size,50,"verified first batch stays accessible");
 // A service boundary invalidates even fresh positive decisions. Trigger a refresh
 // immediately, and expose a retry if the last visible dish disappears during an outage.
 location={...location,point:{latitude:26.87,longitude:80.95}};
 products=[{id:1,available:true,saleMode:'UNIT',serviceAvailability:{
  evaluatedAt:new Date(now).toISOString(),nextChangeAt:new Date(66000).toISOString(),
  requestStartedMonotonic:now,receivedMonotonic:now
 }}];
 render();await advance(64900);reads.at(-1).resolve();await flush();
 assert.equal(view.ids.size,1);
 const beforeCutoff=reads.length;
 await advance(66001);
 assert.equal(view.ids,null);
 assert.equal(view.pending,true);
 await advance(66151);
 assert.equal(reads.length,beforeCutoff+1,'cutoff triggers a read without waiting for periodic polling');
 reads.at(-1).reject(Error('cutoff refresh failed'));await flush();
 assert.equal(view.error,true,'expired visible dishes cannot hide a refresh failure');
 assert.equal(view.pending,false);
 view.retry();await flush();await advance(66301);
 reads.at(-1).resolve({availableProductIds:[]});await flush();
 assert.equal(view.error,false);
 assert.equal(view.complete,true);
 assert.equal(view.ids.size,0);
 // A Retry-After of 12 seconds must not be shortened to the former five-second cap.
 view.retry();await flush();await advance(66451);
 const beforeRateLimit=reads.length;
 reads.at(-1).reject(new ApiError(429,12000));await flush();
 await advance(71451);
 assert.equal(reads.length,beforeRateLimit);
 await advance(78450);
 assert.equal(reads.length,beforeRateLimit);
 await advance(78451);
 assert.equal(reads.length,beforeRateLimit+1);
 reads.at(-1).reject(new ApiError(429,12000));await flush();
 // Even a manual retry must respect the server cooldown left by an exhausted read.
 view.retry();await flush();await advance(78601);
 assert.equal(reads.length,beforeRateLimit+1);
 await advance(90451);
 assert.equal(reads.length,beforeRateLimit+2);
 reads.at(-1).resolve({availableProductIds:[]});await flush();
 assert.equal(view.complete,true);
 // The whole-cart quote used by the menu's Add control also recovers transport
 // failures, but an intervening cart/address/branch change cancels its retry.
 const requested=[{productId:1,quantity:2,weightGrams:null}];
 let current=true;
 const beforeCartQuote=reads.length;
 const cartQuote=view.verifyCart(requested,new AbortController().signal,()=>current);
 await flush();
 assert.equal(reads.length,beforeCartQuote+1);
 reads.at(-1).reject(new ApiError(0,null,'CONNECTION_FAILED'));await flush();
 await advance(91950);assert.equal(reads.length,beforeCartQuote+1);
 await advance(91951);assert.equal(reads.length,beforeCartQuote+2);
 assert.equal(reads.at(-1).items[0].quantity,2);
 reads.at(-1).resolve({provisionalWindows:[{id:5,serviceDate:'2099-12-28',startsAt:'18:00',endsAt:'19:00'}]});
 assert.equal(await cartQuote,true);
 const beforeStaleQuote=reads.length;
 const staleQuote=view.verifyCart(requested,new AbortController().signal,()=>current);
 const rejected=assert.rejects(staleQuote,{name:'AbortError'});
 await flush();
 reads.at(-1).reject(new ApiError(503,1000));await flush();
 current=false;
 await advance(92951);
 await rejected;
 assert.equal(reads.length,beforeStaleQuote+1,'never retry a superseded cart');
 for(const hook of hooks)hook.cleanup?.();
});
