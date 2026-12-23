const test=require('node:test'),assert=require('node:assert/strict'),fs=require('node:fs'),vm=require('node:vm'),ts=require('typescript'),jsx=require('react/jsx-runtime');
function fixture({defer=false,explicit=true,prefer=true,connected=true}={}){
 const effects=[],frames=[],calls=[];const previous={isConnected:connected,focus:()=>{calls.push('previous');document.activeElement=previous;}};
 let blocked=defer;const target={isConnected:true,focus:()=>{calls.push('target');if(!blocked)document.activeElement=target;}};
 const document={activeElement:previous,body:{style:{}},documentElement:{style:{}},getElementById:()=>target};
 const surface={showModal:()=>{},close:()=>{}},exports={};const mocks={react:{useLayoutEffect:callback=>effects.push(callback),useId:()=> 'sheet',useRef:()=>({current:surface})},'react/jsx-runtime':jsx,'@/hooks/useStorefrontFeatures':{useStorefrontFeatures:()=>({futuristicStorefrontV2:true})},'@/hooks/useMenuSheetDismiss':{useMenuSheetDismiss:()=>()=>{}},'@/lib/language':{T:()=>null,useTranslation:()=>text=>text},'./MenuDiscoverySheet.module.css':{default:{}}};
 vm.runInNewContext(ts.transpileModule(fs.readFileSync('components/menu/MenuDiscoverySheet.tsx','utf8'),{compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022,jsx:ts.JsxEmit.ReactJSX}}).outputText,{exports,require:id=>mocks[id],document,window:{scrollY:100,scrollX:0,scrollTo:()=>{}},requestAnimationFrame:fn=>frames.push(()=>{blocked=false;fn();})});
 exports.default({title:'Sizes',onClose:()=>{},restoreFocus:prefer?target:undefined,returnFocusId:explicit?'paired-size-trigger':undefined});const cleanup=effects[0]();cleanup();return {calls,frames,document,target,previous};
}
test('an explicit return target wins over an earlier connected overlay trigger',()=>{const f=fixture();assert.equal(f.calls[0],'target');assert.equal(f.document.activeElement,f.target);});
test('explicit target restoration retries after the closing modal releases focus',()=>{const f=fixture({defer:true});assert.equal(f.document.activeElement,f.previous);while(f.frames.length)f.frames.shift()();assert.equal(f.document.activeElement,f.target);assert.ok(f.calls.every(value=>value==='target'));});
test('sheets without an explicit return target preserve their previous focus',()=>{const f=fixture({explicit:false,prefer:false});assert.equal(f.document.activeElement,f.previous);assert.equal(f.calls[0],'previous');});

test('fallback IDs preserve an existing close trigger, including clear-cart cancellation',()=>{const f=fixture({prefer:false});assert.equal(f.document.activeElement,f.previous);assert.equal(f.calls[0],'previous');});
test('a fallback ID is used when clearing the cart removes its original trigger',()=>{const f=fixture({prefer:false,connected:false});assert.equal(f.document.activeElement,f.target);});

test('layout cleanup resolves fallback after React removes the clear-cart trigger',()=>{const f=fixture({prefer:false});f.previous.isConnected=false;while(f.frames.length)f.frames.shift()();assert.equal(f.document.activeElement,f.target);});

test('a delayed restore preserves focus the customer moved to another control',()=>{
 const f=fixture({defer:true});
 const search={isConnected:true};
 f.document.activeElement=search;
 while(f.frames.length)f.frames.shift()();
 assert.equal(f.document.activeElement,search);
});

test('a completed restore never refocuses the same connected trigger on a later frame',()=>{
 const f=fixture();
 f.document.activeElement=f.document.body;
 while(f.frames.length)f.frames.shift()();
 assert.equal(f.document.activeElement,f.document.body);
 assert.deepEqual(f.calls,['target']);
});

test('dish overlay never enters the native top layer, moves the menu, or schedules stale focus',()=>{
 const effects=[],frames=[],calls=[],observers=[],scrolls=[];
 let document;
 const window={scrollY:100,scrollX:0,scrollTo:({top,left})=>{window.scrollY=top;window.scrollX=left;scrolls.push(top);}};
 class Element {
  constructor(parent=null,inert=false){this.parentElement=parent;this.inert=inert;this.children=[];this.style={};this.isConnected=true;if(parent)parent.children.push(this);}
  focus(){document.activeElement=this;calls.push(this);}
 }
 const body=new Element(),root=new Element(),host=new Element(body),other=new Element(body,true),menu=new Element(host),trigger=new Element(menu),overlay=new Element(host),surface=new Element(overlay),close=new Element(surface);
 body.style={position:'relative',top:'2px',overflow:'clip'};root.style.overflow='auto';
 surface.showModal=()=>assert.fail('native modal must not open');
 surface.close=()=>assert.fail('native modal must not close');
 surface.querySelector=()=>close;
 document={body,documentElement:root,activeElement:trigger,querySelector:()=>host};
 class Observer {
  constructor(fn){this.fn=fn;observers.push(this);}
  observe(){}
  disconnect(){this.disconnected=true;}
 }
 const exports={},mocks={react:{useLayoutEffect:callback=>effects.push(callback),useId:()=> 'sheet',useRef:()=>({current:surface})},'react-dom':{createPortal:node=>node},'react/jsx-runtime':jsx,'@/hooks/useStorefrontFeatures':{useStorefrontFeatures:()=>({futuristicStorefrontV2:true})},'@/hooks/useMenuSheetDismiss':{useMenuSheetDismiss:()=>()=>{}},'@/lib/language':{T:()=>null,useTranslation:()=>text=>text},'./MenuDiscoverySheet.module.css':{default:{}}};
 vm.runInNewContext(ts.transpileModule(fs.readFileSync('components/menu/MenuDiscoverySheet.tsx','utf8'),{compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022,jsx:ts.JsxEmit.ReactJSX}}).outputText,{exports,require:id=>mocks[id],document,HTMLElement:Element,MutationObserver:Observer,window,requestAnimationFrame:fn=>frames.push(fn)});
 for(let i=0;i<3;i++){
  exports.default({title:'Dish',onClose:()=>{},inlineModal:true,stableMenuLayer:true,restoreFocus:trigger});
  const cleanup=effects.pop()();
  assert.equal(menu.inert,true);
  assert.equal(document.activeElement,close);
  assert.equal(body.style.position,'relative');
  assert.equal(body.style.top,'2px');
  assert.equal(root.style.overflow,'hidden');
  const late=new Element(host);observers.at(-1).fn();assert.equal(late.inert,true);
  cleanup();
  assert.equal(menu.inert,false);assert.equal(late.inert,false);
  assert.equal(other.inert,true,'a pre-existing inert element is not unlocked');
  assert.deepEqual(body.style,{position:'relative',top:'2px',overflow:'clip'});
  assert.equal(root.style.overflow,'auto');assert.equal(document.activeElement,trigger);
  assert.equal(observers.at(-1).disconnected,true);assert.equal(frames.length,1);
  surface.isConnected=false;
  window.scrollY=280; // WebKit's delayed focus scroll, after the overlay has unmounted.
  if(i===1)document.activeElement=late;
  frames.shift()();
  assert.equal(window.scrollY,i===1?280:100,'restore only the original focus target');
  assert.equal(scrolls.length,i===0?1:i===1?1:2);
  window.scrollY=100;surface.isConnected=true;document.activeElement=trigger;
 }
});
