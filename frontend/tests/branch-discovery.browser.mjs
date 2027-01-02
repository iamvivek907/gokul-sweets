import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
import {mkdir} from 'node:fs/promises';
const {chromium}=createRequire(import.meta.url)(process.env.PLAYWRIGHT_MODULE??'playwright');
const browser=await chromium.launch({headless:true}),base=process.env.BROWSER_BASE??'http://127.0.0.1:3311';
const branch={id:1,code:'TEST',name:'Test Gokul branch',active:true,address:'Test address',city:'Test city',phone:'9000000000',openingTime:'08:00:00',closingTime:'22:00:00',pickupAvailable:true,latitude:26.8500007,longitude:80.9400003,updatedAt:"2026-12-31T09:00:00"};
const product=(id,name,categoryId,categoryName,price)=>({id,name,categoryId,categoryName,description:'Synthetic menu item',price,imageUrl:null,available:true,saleMode:'UNIT',minimumWeightGrams:null,weightStepGrams:null});
const main=product(1,'Test meal',2,'Meals',340),addon=product(2,'Test sweet',1,'Sweets',140),drink=product(3,'Test drink',3,'Drinks',20);
const offer={rebateId:1,code:'TESTSAVE',name:'Test spend saving',scope:'GENERAL',rebateType:'SLAB',description:null,rebateAmount:69,payableAfterRebate:293,minimumOrderAmount:100,maximumDiscountAmount:100,nextSlabMinimumOrderAmount:500,nextSlabRebateAmount:100,amountNeededForNextSlab:143};
try {
 for(const width of [390,1440]) {
  const context=await browser.newContext({viewport:{width,height:900},serviceWorkers:'block'}),page=await context.newPage();
  const expires=new Date(Date.now()+14*60000).toISOString(),date=new Intl.DateTimeFormat('en-CA',{timeZone:'Asia/Kolkata'}).format(new Date(Date.now()+86400000));
  const slot={id:1,branchId:1,slotDate:date,startTime:'18:00:00',endTime:'19:00:00',capacity:50,bookedCount:1,remainingCapacity:49,priorityCapacity:0,priorityBookedCount:0,remainingPriorityCapacity:0,priorityCharge:0,active:true};
  let quoteFailure=true,visual=true,quoteHang=width===390,updateHang=width===390,releaseQuote,releaseUpdate;
  let branchWrites=0,savedBranch={...branch},failBranchTiles=false,failedTileRequests=0;
  let updated=false,quoteCalls=0,updateCalls=0,checkCalls=0,paymentCalls=0,version=0,conflict=false;
  const line=p=>({id:p.id,productId:p.id,productName:p.name,saleMode:'UNIT',quantity:1,weightGrams:null,unitPrice:p.price,taxRate:5,taxAmount:p.price*.05,lineTotal:p.price*1.05});
  const order=()=>({id:1,orderNumber:'GKS-SYNTHETIC',branchId:1,pickupSlotId:1,branchName:branch.name,branchAddress:branch.address,pickupDate:date,pickupStartTime:'18:00:00',pickupEndTime:'19:00:00',pickupType:'NORMAL',fulfillmentType:'PICKUP',customerName:'Test customer',maskedCustomerPhone:'******0000',orderStatus:'PENDING_PAYMENT',paymentStatus:null,items:updated?[line(main),line(addon)]:[line(main)],subtotal:updated?480:340,taxAmount:updated?24:17,priorityCharge:0,convenienceFee:5,convenienceFeeTax:0,totalAmount:updated?509:362,reservationExpiresAt:expires,createdAt:new Date().toISOString(),updatedAt:new Date().toISOString()});
  const headers={'Access-Control-Allow-Origin':base,'Access-Control-Allow-Credentials':'true','X-Staff-CSRF':'csrf','Access-Control-Expose-Headers':'X-Staff-CSRF'};
  // A reopened map may reuse decoded images even with browser HTTP routing enabled.
  // Do not cache fixture tiles; exercise a real failed image response before retrying.
  await context.route("https://tile.openstreetmap.org/**", route => {
   const headers={"Cache-Control":"no-store"};
   if(failBranchTiles){failedTileRequests++;return route.fulfill({status:503,headers,body:"Map tile unavailable"});}
   return route.fulfill({headers,contentType:"image/svg+xml",body:'<svg xmlns="http://www.w3.org/2000/svg" width="256" height="256"><rect width="256" height="256" fill="#eee"/></svg>'});
  });
  await context.route('**/api/**',async route=>{
   const req=route.request(),u=new URL(req.url()),p=u.pathname;let json=[];
   if(req.method()==='OPTIONS')return route.fulfill({status:204,headers:{...headers,'Access-Control-Allow-Methods':'GET,POST,PUT,DELETE,OPTIONS','Access-Control-Allow-Headers':'content-type,x-staff-csrf,if-match'}});
   if(p==='/api/storefront/features')json={customerHomeV2:visual,preHomeIntentGateway:false,futuristicStorefrontV2:visual,contextualStorefrontV2:true,branchExperience:true,pickupAddOns:true,acceptedCheckoutQuote:true,checkoutExperienceV2:visual,futureOrderingDays:30,today:date};
   else if(p==='/api/branches')json=[branch];
   else if(p==='/api/branches/1')json=branch;
   else if(p==='/api/branches/1/discovery')json={offerings:[{title:'Configured branch speciality',description:'A published description supplied by the branch.'}],overallExperience:{average:4.3,count:12},topRatedItems:[{productId:2,name:addon.name,imageUrl:null,categoryId:1,average:4.6,count:7,review:{comment:'Carefully packed and a pleasant pickup experience.',overallRating:5}}]};
   else if(p==='/api/branches/1/discovery/reviews')json={reviews:[{comment:'A lovely meal from Gokul.',overallRating:5,displayName:'Customer'}],nextBefore:null};
   else if(p==='/api/menu')json=[{id:2,name:'Meals',description:'Meal choices',displayOrder:0,products:[main]},{id:1,name:'Sweets',description:'Sweet choices',displayOrder:1,products:[addon]},{id:3,name:'Drinks',displayOrder:2,products:[drink]}];
   else if(p==='/api/reviews/product-summaries')json=[];
   else if(p==='/api/orders/GKS-SYNTHETIC')json=order();
   else if(p.endsWith('/rebate-spend-targets'))json=updated?[]:[offer];
   else if(p.endsWith('/available-rebates'))json=[updated?{...offer,rebateAmount:100,amountNeededForNextSlab:null,nextSlabRebateAmount:null}:offer];
   else if(p==='/api/menu/pickup-addons')json=updated?[]:[{product:addon,weightGrams:null,portionPrice:140,portionTotal:147,reason:'Often ordered with Test meal'},{product:drink,weightGrams:null,portionPrice:20,portionTotal:21,reason:'A refreshing addition'},{product:product(4,'Test snack',1,'Sweets',40),weightGrams:null,portionPrice:40,portionTotal:42,reason:'A small extra'}];
   else if(p==='/api/menu/pickup-addons/check'){assert.equal(u.searchParams.get('orderNumber'),'GKS-SYNTHETIC');assert.equal(req.postDataJSON().items.length,2);checkCalls++;json={orderable:true};}
   else if(p==='/api/orders/GKS-SYNTHETIC/quote'){quoteCalls++;if(quoteHang)await new Promise(resolve=>releaseQuote=resolve);assert.equal(req.postDataJSON().items.length,2);if(quoteFailure)return route.fulfill({status:409,json:{message:'Pickup availability changed. Reduce quantity or choose another pickup time.'},headers});json={token:'test-quote',subtotal:'480.00',taxAmount:'24.00',priorityCharge:'0.00',convenienceFee:'5.00',convenienceFeeTax:'0.00',totalAmount:'509.00',currency:'INR',expiresAt:expires,items:[]};}
   else if(p==='/api/orders/GKS-SYNTHETIC/checkout'){updateCalls++;assert.equal(req.method(),'PUT');assert.equal(req.postDataJSON().quoteToken,'test-quote');updated=true;if(updateHang)await new Promise(resolve=>releaseUpdate=resolve);json=order();}
   else if(p==='/api/payments'){paymentCalls++;json={};}
   else if(p==='/api/admin/auth/me')json={staffId:1,username:'test',fullName:'Test admin',roleName:'OWNER_ADMIN',branchIds:[1],permissions:['BRANCH_MANAGE','MENU_MANAGE']};
   else if(p==='/api/admin/branches')json=[savedBranch];
   else if(p==='/api/admin/branches/1' && req.method()==='PUT'){
    const {expectedUpdatedAt,locationConfirmed,...input}=req.postDataJSON();
    if(expectedUpdatedAt!==savedBranch.updatedAt)return route.fulfill({status:409,headers,json:{message:"Branch settings changed. Reload before saving."}});
    if(input.latitude!==savedBranch.latitude||input.longitude!==savedBranch.longitude)assert.equal(locationConfirmed,true,"changing coordinates requires explicit map confirmation");
    branchWrites++;savedBranch={...savedBranch,...input,updatedAt:`2026-12-31T09:00:0${branchWrites}`};json=savedBranch;
   }
   else if(p==='/api/admin/branches/1/offerings') {
    if(req.method()==='PUT'){assert.equal(req.headers()['if-match'],String(version));if(conflict)return route.fulfill({status:409,json:{message:'Branch offerings changed. Reload before saving.'},headers});version++;}
    json={version,draft:[{title:'Draft offering',description:'Private draft description'}],published:[]};
   }
   else if(p==='/api/admin/branches/1/experience')json={branchId:1,editVersion:0,publishedRevision:0};
   else if(p.endsWith('/availability'))json={today:date,maximumDate:date,dates:[{date,available:true,slots:[{slot,normalAvailable:true,priorityAvailable:false}]}]};
   else if(p.includes('inventory'))json={orderable:true,available:true,items:[],pickupSlots:[slot],earliestDate:date};
   try{return await route.fulfill({json,headers});}catch{/* Deliberately stalled responses may be aborted by a deadline. */}
  });
  await context.addInitScript(({branch,main,slot,date,expires})=>{
   if(localStorage.getItem('gokul-cart'))return;
   localStorage.setItem('gokul-selected-branch',JSON.stringify(branch));localStorage.setItem('gokul-cart',JSON.stringify({branchId:1,items:[{product:main,quantity:1,weightGrams:null}]}));
   localStorage.setItem('gokul-customer-details',JSON.stringify({name:'Test customer',phone:'9000000000'}));localStorage.setItem('gokul-selected-pickup-slot',JSON.stringify({date,slot,pickupType:'NORMAL'}));
   localStorage.setItem('gokul-pending-order',JSON.stringify({orderId:1,orderNumber:'GKS-SYNTHETIC',orderStatus:'PENDING_PAYMENT',branchId:1,pickupSlotId:1,totalAmount:362,reservationExpiresAt:expires,createdAt:new Date().toISOString(),cartFingerprint:'1:UNIT:1:-'}));
  },{branch,main,slot,date,expires});
  async function readable(selector,backgroundSelector){const ratios=await page.locator(selector).evaluateAll((nodes,backgroundSelector)=>{const lum=color=>{const values=color.match(/\d+(?:\.\d+)?/g).slice(0,3).map(Number).map(v=>{const x=v/255;return x<=.04045?x/12.92:((x+.055)/1.055)**2.4;});return values[0]*.2126+values[1]*.7152+values[2]*.0722;};return nodes.map(node=>{const fg=lum(getComputedStyle(node).color),bg=lum(getComputedStyle(node.closest(backgroundSelector)).backgroundColor);return (Math.max(fg,bg)+.05)/(Math.min(fg,bg)+.05);});},backgroundSelector);assert.ok(ratios.length&&ratios.every(r=>r>=4.5),`${selector} small labels retain readable contrast`);}
  await page.goto(`${base}/branches/1`);await page.getByRole('heading',{name:'Configured branch speciality'}).waitFor();await page.getByText('12 published reviews · overall experience').waitFor();await page.getByText('Carefully packed and a pleasant pickup experience.').waitFor();await readable('.branch-home-hero .gokul-overline','.branch-home-hero');assert.equal(await page.getByText('Private customer').count(),0);
  if(process.env.SCREENSHOT_DIR){await mkdir(process.env.SCREENSHOT_DIR,{recursive:true});await page.locator('.gokul-mobile-launch').waitFor({state:'hidden'});await page.screenshot({path:`${process.env.SCREENSHOT_DIR}/branch-discovery-${width}.png`,fullPage:true});}
  await page.goto(`${base}/menu`);await page.getByRole('region',{name:'Meals menu items'}).waitFor();await page.getByRole('region',{name:'Sweets menu items'}).waitFor();if(width<=640)assert.equal(await page.getByRole('button',{name:'All',exact:true}).getAttribute('aria-pressed'),'true','initial All collection includes every category');assert.equal(await page.getByRole('region',{name:'Sweets menu items'}).locator('.gokul-product-card').getByText('Test sweet',{exact:true}).count(),1);assert.equal(await page.getByRole('region',{name:'Meals menu items'}).locator('.gokul-product-card').getByText('Test sweet',{exact:true}).count(),0);
  assert.equal(await page.locator('.customer-branch-rating').count(),0,'restaurant-level ratings do not occupy menu space');
  if(process.env.SCREENSHOT_DIR){await page.locator('.gokul-mobile-launch').waitFor({state:'hidden'});await page.screenshot({path:`${process.env.SCREENSHOT_DIR}/grouped-menu-${width}.png`,fullPage:true});}
  await page.goto(`${base}/`);
  const ratingSummary=page.locator('.customer-branch-rating');
  await ratingSummary.waitFor();
  assert.equal(await ratingSummary.getAttribute('aria-haspopup'),'dialog');
  assert.match(await ratingSummary.innerText(),/4\.3/);
  assert.match(await ratingSummary.innerText(),/12/);
  assert.ok((await ratingSummary.boundingBox()).height>=44,'rating has a comfortable touch target');
  await readable('.customer-branch-rating-score','.customer-branch-rating');
  await readable('.customer-branch-rating-copy','.customer-branch-rating');
  await page.locator('.gokul-mobile-launch').waitFor({state:'hidden'});
  await ratingSummary.click();
  const reviewSheet=page.getByRole('dialog',{name:'Customer reviews'});
  await reviewSheet.waitFor();
  await reviewSheet.getByText('A lovely meal from Gokul.').waitFor();
  assert.equal(new URL(page.url()).pathname,'/','reviews must never leave the ordering Home');
  await reviewSheet.getByRole('button',{name:'5 ★',exact:true}).click();
  await reviewSheet.getByText('A lovely meal from Gokul.').waitFor();
  await reviewSheet.getByRole('button',{name:'Close',exact:true}).click();
  await reviewSheet.waitFor({state:'detached'});
  assert.equal(new URL(page.url()).pathname,'/');
  await page.goto(`${base}/checkout/review`);await page.getByRole('heading',{name:'Save on this order'}).waitFor();await readable('.checkout-experience-head small','.checkout-experience-head');await page.getByRole('button',{name:'Find available offers'}).click();await page.getByText('Test spend saving',{exact:true}).waitFor();await page.getByRole('button',{name:'Add Test sweet',exact:true}).waitFor();
  const rail=page.getByRole('region',{name:'Suggested add-ons'});assert.equal(await rail.evaluate(node=>{const cards=Array.from(node.children).map(c=>c.getBoundingClientRect());return cards.every(c=>Math.abs(c.top-cards[0].top)<1)&&getComputedStyle(node).overflowX==='auto';}),true,'add-ons stay in a horizontal scrolling row');if(width===390){assert.equal(await rail.evaluate(node=>node.scrollWidth>node.clientWidth),true);await rail.focus();await page.keyboard.press('ArrowRight');await page.waitForFunction(()=>document.querySelector('[aria-label="Suggested add-ons"]').scrollLeft>0);await rail.evaluate(node=>node.scrollLeft=0);}
  const addY=await page.getByRole('button',{name:'Add Test sweet',exact:true}).evaluate(node=>node.getBoundingClientRect().top+scrollY),codeY=await page.getByText('Have a creator or exclusive code?',{exact:true}).evaluate(node=>node.getBoundingClientRect().top+scrollY);assert.ok(addY<codeY,'add-ons must be next to offer cards before the code and payment controls');
  if(width===390)assert.equal(await page.getByRole('complementary',{name:'Checkout action'}).evaluate(node=>getComputedStyle(node).position),'fixed');
  if(process.env.SCREENSHOT_DIR){await page.locator('.gokul-mobile-launch').waitFor({state:'hidden'});await page.screenshot({path:`${process.env.SCREENSHOT_DIR}/offer-addons-${width}.png`,fullPage:true});}
  await page.getByRole('button',{name:'Add Test sweet',exact:true}).click();await page.getByText('We couldn’t complete this addition.',{exact:false}).waitFor({timeout:20000});if(quoteHang){quoteHang=false;releaseQuote();console.log('Stalled quote refresh releases checkout and restores cart');}
  assert.equal(new URL(page.url()).pathname,'/checkout/review');assert.equal(await page.evaluate(()=>JSON.parse(localStorage.getItem('gokul-cart')).items.length),1);assert.equal(await page.getByRole('checkbox',{name:'I have reviewed the updated total and offers.'}).isDisabled(),true);assert.equal(await page.getByRole('button',{name:/^(Continue to payment|Review updated total)$/i}).isDisabled(),true);
  await page.getByRole('button',{name:'Adjust quantities or pickup here',exact:true}).click();await page.getByRole('dialog',{name:'Adjust your pickup here'}).waitFor();await page.getByRole('button',{name:'Keep current pickup',exact:true}).click();quoteFailure=false;
  await page.getByRole('button',{name:'Add Test sweet',exact:true}).click();
  if(updateHang){await page.getByText('We couldn’t confirm the updated reservation.',{exact:false}).first().waitFor({timeout:20000});assert.equal(await page.evaluate(()=>JSON.parse(localStorage.getItem('gokul-cart')).items.length),2,'uncertain server mutation retains the addition');assert.equal(await page.getByRole('button',{name:/^(Continue to payment|Review updated total)$/i}).evaluateAll(buttons=>buttons.every(button=>button.disabled)),true,'uncertain updates must expose no enabled payment action');if(process.env.SCREENSHOT_DIR)await page.screenshot({path:`${process.env.SCREENSHOT_DIR}/uncertain-update-${width}.png`,fullPage:true});const recheck=page.getByRole('button',{name:'Recheck current cart and total',exact:true});assert.equal(await recheck.isEnabled(),true,'the retained cart must have an available recovery action');updateHang=false;releaseUpdate();await recheck.click();console.log('Uncertain reservation update safely rechecks the retained cart');}
  await page.getByText('Addition checked. Review the updated total and choose any available offer before payment.',{exact:true}).waitFor();await page.getByRole('checkbox',{name:'I have reviewed the updated total and offers.'}).waitFor();
  assert.equal(checkCalls,2);assert.equal(quoteCalls,width===390?3:2);assert.equal(updateCalls,width===390?2:1);assert.equal(paymentCalls,0);assert.equal(await page.getByRole('button',{name:/^(Continue to payment|Review updated total)$/i}).isDisabled(),true);
  assert.equal(await page.evaluate(()=>JSON.parse(localStorage.getItem('gokul-pending-order')).reservationExpiresAt),expires);assert.equal(await page.evaluate(()=>JSON.parse(localStorage.getItem('gokul-pending-order')).totalAmount),509);
  await page.getByRole('checkbox',{name:'I have reviewed the updated total and offers.'}).check();assert.equal(await page.getByRole('button',{name:/^(Continue to payment|Review updated total)$/i}).isEnabled(),true);
  assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth),false);
  await page.getByRole('button',{name:'Adjust quantities or pickup',exact:true}).click();await page.getByLabel('Test meal quantity',{exact:true}).fill('2');quoteFailure=true;
  await page.getByRole('button',{name:'Check & apply changes',exact:true}).click();await page.getByRole('dialog',{name:'Adjust your pickup here'}).getByRole('alert').filter({hasText:'Pickup availability changed'}).waitFor();
  assert.equal(await page.evaluate(()=>JSON.parse(localStorage.getItem('gokul-cart')).items[0].quantity),1);assert.equal(updateCalls,width===390?2:1);assert.equal(paymentCalls,0);
  await page.getByRole('button',{name:'Keep current pickup',exact:true}).click();assert.equal(new URL(page.url()).pathname,'/checkout/review');
  await page.goto(`${base}/checkout/offers/GKS-SYNTHETIC`);await page.getByRole('button',{name:'Adjust quantities or pickup',exact:true}).waitFor();await page.getByRole('button',{name:'Adjust quantities or pickup',exact:true}).click();await page.getByRole('dialog',{name:'Adjust your pickup here'}).waitFor();await page.getByRole('button',{name:'Keep current pickup',exact:true}).click();
  if(width===390){
   visual=false;await page.evaluate(()=>sessionStorage.removeItem('gokul-storefront-settings'));
   for(const route of ['/checkout/review','/checkout/offers/GKS-SYNTHETIC']){
    await page.goto(`${base}${route}`);await page.getByRole('button',{name:/^(Continue to payment|Review updated total)$/i}).waitFor();
    assert.equal(await page.locator('.future-storefront').count(),0);
    assert.equal(await page.getByRole('button',{name:/^(Continue to payment|Review updated total)$/i}).count(),1,'only one visible payment action with both visual flags OFF');
   }
  }
  await page.goto(`${base}/admin/branches`);await page.getByRole('button',{name:/Test Gokul branch/}).first().click();
  const picker=page.getByRole("region",{name:"Branch location"});
  assert.equal(await page.getByLabel("Latitude",{exact:true}).count(),0);
  await picker.getByRole("button",{name:"Review or change location on map"}).click();
  const confirmEntrance=picker.getByRole("button",{name:"Confirm branch entrance"});
  const saveBranch=page.getByRole("button",{name:"Save Changes",exact:true});
  assert.equal(await saveBranch.isDisabled(),true,"cannot save while a map edit is open");
  // Deterministic identical GPS fixes, with delayed callbacks controlled by the test.
  await page.evaluate(()=>{window.branchGpsCallbacks=[];Object.defineProperty(navigator.geolocation,"getCurrentPosition",{configurable:true,value:success=>window.branchGpsCallbacks.push(success)});});
  const map=picker.getByLabel("Branch entrance map");
  const locate=picker.getByRole("button",{name:"Find my current location"});
  const releaseGps=()=>page.evaluate(({latitude,longitude})=>{const callback=window.branchGpsCallbacks.shift();if(!callback)throw new Error("GPS request missing");callback({coords:{latitude,longitude,accuracy:5}});},branch);
  const waitForPinOffset=(centred)=>page.waitForFunction(centred=>{
    const map=document.querySelector('[aria-label="Branch entrance map"]');
    const pin=map?.querySelector(".delivery-location-pin");
    if(!map||!pin)return false;
    const m=map.getBoundingClientRect(),p=pin.getBoundingClientRect();
    const delta=Math.abs((p.left+p.width/2)-(m.left+m.width/2));
    return centred?delta<5:delta>30;
  },centred);
  const dragMap=async()=>{
    await map.scrollIntoViewIfNeeded();
    const box=await map.boundingBox();assert.ok(box);
    await page.mouse.move(box.x+box.width/2,box.y+box.height/2);
    await page.mouse.down();await page.mouse.move(box.x+box.width/2+70,box.y+box.height/2,{steps:12});await page.mouse.up();
    await waitForPinOffset(false);
  };
  await locate.click();await releaseGps();await waitForPinOffset(true);
  await dragMap();
  await locate.click();await releaseGps();await waitForPinOffset(true);
  // A manual pan after requesting GPS must win over a delayed fix.
  await locate.click();await dragMap();await releaseGps();
  await page.evaluate(()=>new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve))));
  await waitForPinOffset(false);
  assert.equal(await picker.getByText(/GPS accuracy/).count(),0);
  await locate.click();await releaseGps();await waitForPinOffset(true);
  await confirmEntrance.click();
  assert.equal(branchWrites,0,"review confirmation does not write");
  await saveBranch.click();
  await page.getByText("Branch Test Gokul branch updated successfully.").waitFor();
  assert.equal(savedBranch.latitude,branch.latitude,"review preserves all seven decimal places");
  assert.equal(savedBranch.longitude,branch.longitude);
  await picker.getByRole("button",{name:"Review or change location on map"}).click();
  await picker.getByRole("button",{name:"Use map centre"}).click();
  await picker.getByRole("button",{name:"Use map centre"}).click();
  await confirmEntrance.waitFor();
  await page.waitForFunction(()=>[...document.querySelectorAll('button')].some(b=>b.textContent==="Confirm branch entrance"&&!b.disabled));
  await picker.getByRole("button",{name:"Cancel",exact:true}).click();
  assert.equal(branchWrites,1,"cancel never writes the branch");
  failBranchTiles=true;
  await picker.getByRole("button",{name:"Review or change location on map"}).click();
  await picker.getByRole("button",{name:"Retry map"}).waitFor();
  assert.ok(failedTileRequests>0,"retry path must exercise a failed tile response, not cached imagery");
  assert.equal(await confirmEntrance.isDisabled(),true,"unloaded imagery cannot confirm an entrance");
  failBranchTiles=false;
  await picker.getByRole("button",{name:"Retry map"}).click();
  await picker.getByRole("button",{name:"Use map centre"}).click();
  await picker.getByLabel("Branch entrance map").click({position:{x:100,y:100}});
  await confirmEntrance.click();
  assert.equal(branchWrites,1,"pin confirmation only changes the unsaved form");
  await page.getByRole("button",{name:"Save Changes",exact:true}).click();
  await page.getByText("Branch Test Gokul branch updated successfully.").waitFor();
  assert.equal(branchWrites,2);
  assert.ok(savedBranch.latitude!==branch.latitude || savedBranch.longitude!==branch.longitude);
  // Another administrator moves the pin while this form still has its older revision.
  await page.waitForFunction(()=>[...document.querySelectorAll("button")].some(b=>b.textContent?.trim()==="Save Changes"&&!b.disabled));
  savedBranch={...savedBranch,latitude:26.851,longitude:80.941,updatedAt:"2026-12-31T09:00:09"};
  await saveBranch.click();
  await page.getByText("Branch settings changed. Reload before saving.").waitFor();
  assert.equal(branchWrites,2,"stale form is rejected instead of restoring the old pin");
  await page.getByRole("button",{name:"Refresh",exact:true}).click();
  await saveBranch.click();
  await page.getByText("Branch Test Gokul branch updated successfully.").waitFor();
  assert.equal(branchWrites,3);
  assert.equal(savedBranch.latitude,26.851);
  assert.equal(savedBranch.longitude,80.941);
  await page.getByLabel('Offering 1 title',{exact:true}).fill('Updated draft');conflict=true;await page.getByRole('button',{name:'Save offerings draft'}).click();await page.getByRole('alert').filter({hasText:'changed'}).waitFor();assert.equal(version,0);
  await context.close();
 }
 console.log('PASS: branch offerings, scoped rating/review display, grouped menu, offer-adjacent add-ons, own-reservation check, signed quote refresh, unchanged expiry, compact mobile bottom action and required total review.');
}finally{await browser.close();}
