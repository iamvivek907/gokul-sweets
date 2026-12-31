import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
const {chromium,webkit,devices}=createRequire(import.meta.url)(process.env.PLAYWRIGHT_MODULE??'playwright');
const base=process.env.BROWSER_BASE??'http://127.0.0.1:3311';
const date=new Intl.DateTimeFormat('en-CA',{timeZone:'Asia/Kolkata'}).format(new Date(Date.now()+86400000));
const branch={id:1,name:'Main branch',active:true,operational:true,pickupAvailable:true};
const products=Array.from({length:30},(_,i)=>({id:i+1,name:'Dish '+(i+1),description:'Freshly prepared. '.repeat(30),categoryId:1,categoryName:'Sweets',price:50,available:true,saleMode:'UNIT',imageUrl:i===2?'/missing-food.webp':'/arrival-mithai.webp'}));
const headers={'Access-Control-Allow-Origin':base,'Access-Control-Allow-Credentials':'true','Access-Control-Allow-Methods':'GET,POST,OPTIONS','Access-Control-Allow-Headers':'content-type'};
for(const [engine,device] of [[chromium,'Pixel 7'],[webkit,'iPhone 13']]){
 const browser=await engine.launch({headless:true});
 try{
  const context=await browser.newContext({...devices[device],serviceWorkers:'block',reducedMotion:'no-preference'});
  try{
   let releasePreview;
   const previewGate=new Promise(resolve=>{releasePreview=resolve;});
   await context.route('**/api/**',async route=>{
    const path=new URL(route.request().url()).pathname;let json=[];
    if(route.request().method()==='OPTIONS')return route.fulfill({status:204,headers});
    if(path==='/api/storefront/features')json={futuristicStorefrontV2:true,checkoutExperienceV2:true,contextualStorefrontV2:true,smartAvailability:true,deliveryLocalityCheck:true,deliveryAddressBoundaries:true,deliveryCheckout:true,deliveryZones:true,deliveryCapacity:true,customerAccountHub:true,today:date,futureOrderingDays:30};
    else if(path==='/api/branches')json=[branch];else if(path==='/api/branches/1')json=branch;
    else if(path==='/api/menu')json=[{id:1,name:'Sweets',products}];
    else if(path==='/api/menu/appearance')json={banners:[],categories:[]};
    else if(path==='/api/menu/portion-groups')json={groups:[]};
    else if(path==='/api/storefront/customer-identity')json={enabled:true,guestCheckoutEnabled:false};
    else if(path==='/api/customer/identity/me')json={authenticated:true,name:'Test Customer',phone:'+919876543210',checkoutScope:'dish-reopen-test',addresses:[{id:1,label:'Home',addressLine:'House 10 Main Road',locality:'Main Road',postalCode:'274406',latitude:26.85,longitude:80.94}]};
    else if(path==='/api/storefront/delivery/location-check')json={covered:true,availableNow:true};
    else if(path==='/api/storefront/delivery/menu-preview'){await previewGate;json={availableProductIds:products.map(p=>p.id)};}
    else if(path.endsWith('/availability')||path.endsWith('/pickup-discovery'))json={today:date,maximumDate:date,dates:[{date,available:true,items:products.map(p=>({productId:p.id,available:true})),slots:[]}]};
    await route.fulfill({json,headers}).catch(()=>{});
   });
   await context.addInitScript(({branch,date,product,delivery})=>{
    localStorage.setItem('gokul-selected-branch',JSON.stringify(branch));
    localStorage.setItem('gokul-social-follow-popup-seen','true');
    localStorage.setItem('gokul-ordering-tour:v1','seen');
    localStorage.setItem('gokul-pickup-intent',JSON.stringify({branchId:1,date}));
    if(delivery)sessionStorage.setItem('gokul-delivery-mode','delivery');
    localStorage.setItem('gokul-cart',JSON.stringify({branchId:1,items:[{product,quantity:1}]}));
    window.dishDocumentMarker=Math.random().toString(36);
    window.nativeDishOpens=0;
    const show=HTMLDialogElement.prototype.showModal;
    HTMLDialogElement.prototype.showModal=function(){if(this.classList.contains('menu-product-details'))window.nativeDishOpens++;return show.call(this);};
   },{branch,date,product:products[0],delivery:device==='iPhone 13'});
   const page=await context.newPage(),errors=[],navigations=[];
   page.on('pageerror',error=>errors.push(error.message));
   page.on('crash',()=>errors.push('Browser renderer crashed'));
   await page.goto(base+'/menu');
   if(device==='iPhone 13'){
    await page.getByRole('region',{name:'Ordering method'}).getByRole('link',{name:/^Choose delivery address/}).click();
    await page.getByRole('button',{name:/Home House 10 Main Road/}).click();
    await page.getByRole('button',{name:'Use this location'}).click();
    await page.waitForURL('**/menu');
    await page.locator('.delivery-menu-skeleton').waitFor();
    assert.equal(await page.locator('.menu-card-open').count(),0,'unverified food is not shown as unavailable');
    releasePreview();
   }
   await page.locator('#gokul-product-1 .menu-card-open').waitFor();
   await page.locator('.gokul-mobile-launch').waitFor({state:'hidden'});
   const method=page.getByRole('region',{name:'Ordering method'});
   await method.waitFor();
   const activeMode=device==='iPhone 13'?'Delivery':'Pickup';
   assert.equal(await method.locator('[aria-current=true]').innerText(),activeMode);
   assert.equal(await page.locator('.gokul-branch-intro .gokul-overline').textContent(),activeMode==='Delivery'?'Your delivery menu':'Your pickup menu');
   page.on('framenavigated',frame=>{if(frame===page.mainFrame())navigations.push(frame.url());});
   const original=await page.evaluate(()=>({marker:window.dishDocumentMarker,cart:localStorage.getItem('gokul-cart'),bodyPosition:document.body.style.position,bodyOverflow:document.body.style.overflow,rootOverflow:document.documentElement.style.overflow}));
   for(let cycle=0;cycle<36;cycle++){
    const id=[1,1,2,3,15,15][cycle%6];
    const trigger=page.getByRole('button',{name:'View details · Dish '+id,exact:true});
    // WebKit can finish scroll/focus restoration over several animation frames.
    // Require a real, stable hit target before tapping; never bypass an overlay with JS click.
    let hit;
    for(let frame=0;frame<20;frame++){
     if(frame%5===0)await trigger.evaluate(node=>node.scrollIntoView({block:'center',inline:'nearest',behavior:'instant'}));
     await page.evaluate(()=>new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve))));
     hit=await trigger.evaluate(node=>{
      const r=node.getBoundingClientRect(),x=r.left+r.width/2,y=r.top+r.height/2;
      const target=document.elementFromPoint(x,y);
      return {x,y,landed:node.contains(target),target:target?.outerHTML.slice(0,200)};
     });
     if(hit.landed)break;
    }
    assert.equal(hit.landed,true,device+' cycle '+cycle+': touch must land on the dish card; target='+hit.target);
    const {x,y}=hit;
    const beforeY=await page.evaluate(()=>scrollY);
    await page.touchscreen.tap(x,y);
    const dialog=page.getByRole('dialog',{name:'Dish '+id,exact:true});
    await dialog.waitFor();
    assert.equal(await page.evaluate(()=>window.nativeDishOpens),0,'dish details must not re-enter the native top layer');
    assert.equal(await page.evaluate(()=>document.body.style.position),original.bodyPosition,'the menu must not be refixed');
    assert.equal(await page.locator('.page-content').evaluate(node=>!!node.closest('[inert]')),true,'background is inert');
    if(id===3)await dialog.locator('.menu-food-placeholder').waitFor();
    else await dialog.locator('.menu-details-photo img').evaluate(async img=>{await img.decode();});
    const close=dialog.getByRole('button',{name:'Close',exact:true});
    assert.equal(await close.evaluate(node=>node===document.activeElement),true);
    if(cycle===0){
     await page.keyboard.press('Shift+Tab');
     assert.equal(await dialog.evaluate(node=>node.contains(document.activeElement)),true,'reverse Tab stays in the dialog');
    }
    if(cycle%6===4)await page.keyboard.press('Escape');
    else if(cycle%6===2)await page.touchscreen.tap(4,4);
    else await close.tap();
    await dialog.waitFor({state:'detached'});
    assert.equal(await trigger.evaluate(node=>node===document.activeElement),true,'return focus to the actual tapped card');
    assert.equal(await page.locator('.page-content').evaluate(node=>!!node.closest('[inert]')),false,'background is interactive again');
    const after=await page.evaluate(()=>({marker:window.dishDocumentMarker,cart:localStorage.getItem('gokul-cart'),bodyPosition:document.body.style.position,bodyOverflow:document.body.style.overflow,rootOverflow:document.documentElement.style.overflow}));
    assert.deepEqual(after,original,'same document, cart, and scroll-lock state after closing');
    const afterY=await page.evaluate(()=>new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(()=>resolve(scrollY)))));
    assert.ok(Math.abs(afterY-beforeY)<4,device+' cycle '+cycle+': closing must not jump the menu ('+beforeY+' → '+afterY+')');
    assert.equal(await method.locator('[aria-current=true]').innerText(),activeMode,'pickup/delivery selector persists');
    assert.deepEqual(errors,[]);assert.deepEqual(navigations,[]);
   }
   await page.goto(base+'/branches/1');
   await page.locator('.branch-overview').waitFor();
   await page.getByRole('heading',{name:'Pickup or delivery',exact:true}).waitFor();
   assert.equal(await page.getByLabel('Customer footer').getByText('Pickup or delivery',{exact:true}).count(),1);
   assert.equal(await page.getByLabel('Customer footer').getByText('Pickup only',{exact:true}).count(),0);
   console.log('PASS '+device+' repeated touch dish open/close, focus, document and cart');
  }finally{await context.close();}
 }finally{await browser.close();}
}
