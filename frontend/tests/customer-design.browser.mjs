import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
import {mkdir} from 'node:fs/promises';
const {chromium}=createRequire(import.meta.url)(process.env.PLAYWRIGHT_MODULE??'playwright');
const browser=await chromium.launch({headless:true}),base=process.env.BROWSER_BASE??'http://127.0.0.1:3311';
const branch={id:1,code:'TEST',name:'Gokul Tamkuhi Road with a long branch name',active:true,pickupAvailable:true,address:'Test address',phone:'9876543210',operational:true,openingTime:'08:00:00',closingTime:'21:30:00',coverImageUrl:'/arrival-mithai.webp',coverAltText:'Sweets prepared at this branch'};
const otherBranch={...branch,id:2,code:"OTHER",name:"Other Gokul branch",pickupAvailable:false,coverImageUrl:"/missing-branch-cover.png",openingTime:null,closingTime:null};
const sweet={id:1,name:'Gulab Jamun',description:'Fresh sweets for your celebration',saleMode:'WEIGHT',occasionOnly:false,published:true,leadDays:2,pieceGrams:50,categoryName:'Sweets',unitPrice:300,taxPercent:5,imageUrl:'data:image/svg+xml,%3Csvg xmlns="http://www.w3.org/2000/svg" width="600" height="400"%3E%3Crect width="600" height="400" fill="%23c76752"/%3E%3C/svg%3E'};
const today=new Intl.DateTimeFormat('en-CA',{timeZone:'Asia/Kolkata'}).format(new Date());
try{
 for(const [width,themed] of [[320,true],[390,true],[640,true],[1280,true],[390,false]]){
  let authenticated=true,welcomeEnabled=false,directOrdering=false,deliveryPresentation=false,branchListRequests=0,branchCount=2;const logoutError=true,customerName='Vivek Chaurasia',branchExperience=true,bulkFailure=false;
  const context=await browser.newContext({viewport:{width,height:844},serviceWorkers:'block',timezoneId:'America/Los_Angeles'}),page=await context.newPage();page.setDefaultTimeout(15000);
  await context.addInitScript(branch=>{if(!sessionStorage.getItem('test-branch-initialized')){localStorage.setItem('gokul-selected-branch',JSON.stringify(branch));sessionStorage.setItem('test-branch-initialized','true');}localStorage.setItem('gokul-social-follow-popup-seen','true');window.initSendOTP=config=>config.success({accessToken:'test-provider-proof'});},branch);
  await context.route('**/api/**',async route=>{
   const req=route.request(),path=new URL(req.url()).pathname;let json=[];if(req.method()==='OPTIONS')return route.fulfill({status:204,headers:{'Access-Control-Allow-Origin':base,'Access-Control-Allow-Credentials':'true','Access-Control-Allow-Methods':'GET,POST,OPTIONS','Access-Control-Allow-Headers':'content-type,idempotency-key'}});
   if(path==='/api/storefront/features')json={customerHomeV2:directOrdering,preHomeIntentGateway:welcomeEnabled,futuristicStorefrontV2:themed,checkoutExperienceV2:themed,simplifiedCheckout:themed,acceptedCheckoutQuote:themed,customerAccountHub:true,notificationInbox:true,contextualStorefrontV2:true,gokulRewards:true,branchExperience,occasionEnquiries:true,today,...(deliveryPresentation?{deliveryLocalityCheck:true,deliveryAddressBoundaries:true,deliveryCheckout:true,deliveryZones:true,deliveryCapacity:true,futureOrderingDays:30}: {})};
   else if(path==='/api/storefront/customer-identity')json={enabled:true,guestCheckoutEnabled:false};
   else if(path==='/api/customer/identity/me')json={authenticated,name:customerName,phone:'+919876543210',...(deliveryPresentation?{checkoutScope:'test-presentation',addresses:[{id:10,label:'Home',addressLine:'Sample house, Main Road',locality:'Tamkuhi Road',postalCode:'274406',latitude:26.85,longitude:80.94}]}:{})};
   else if(path==='/api/customer/identity/start')return route.fulfill({status:204});
   else if(path==='/api/customer/identity/exchange'){authenticated=true;json={authenticated,name:customerName,phone:'+919876543210'};}
   else if(path==='/api/customer/identity/logout'){if(logoutError)return route.fulfill({status:503,json:{message:'Unavailable'}});authenticated=false;return route.fulfill({status:204});}
   else if(path==='/api/customer/identity/notifications')json={messages:[],unreadCount:1,nextBefore:null,readThrough:0};
   else if(path==='/api/customer/identity/orders/page')json={nextBefore:null,orders:[{orderNumber:'GKS-LONG-OPAQUE-REFERENCE',customerOrderNumber:100,orderStatus:'CONFIRMED',branchId:1,branchName:branch.name,fulfillmentType:'PICKUP',pickupDate:today,totalAmount:250,createdAt:new Date().toISOString(),updatedAt:new Date().toISOString()},{orderNumber:'GKS-UNNUMBERED-REFERENCE-VERY-LONG',orderStatus:'CANCELLED',branchId:1,branchName:branch.name,fulfillmentType:'PICKUP',pickupDate:today,totalAmount:150,createdAt:new Date().toISOString(),updatedAt:new Date().toISOString()}]};
   else if(path==='/api/occasion-enquiries'&&bulkFailure)return route.fulfill({status:503,json:{message:'Unavailable'}});
   else if(path==='/api/occasion-enquiries')json=[{id:'11111111-1111-4111-8111-111111111111',branchId:1,occasionType:'Family celebration',serviceDate:today,guestCount:20,status:'REQUESTED',quotedAmount:null,depositAmount:null,paidAmount:0,nextStep:'Our branch is reviewing your request.',fulfilment:'PICKUP',items:[{productId:1,productName:'Gulab Jamun',quantity:20,unit:'PIECE'}],pricedLines:[],orderNumber:null,balancePaymentOpen:false}];
   else if(path==='/api/customer/identity/rewards')json={balance:42,pendingCoins:8,debt:0,nextExpiry:null,rewards:[],history:[],terms:'Earn from completed orders.',maximumRedemptionPercent:10};
   else if(path==='/api/menu')json=[{id:1,name:'Sweets',products:[{id:1,categoryId:1,categoryName:'Sweets',name:'Gulab Jamun',price:300,saleMode:'WEIGHT',minimumWeightGrams:250,weightStepGrams:50,imageUrl:null,available:true}]}];
   else if(path==='/api/storefront/delivery/quote'&&deliveryPresentation){
    const {serviceDate}=req.postDataJSON();
    json={provisionalWindows:[{id:5,serviceDate,startsAt:'18:00',endsAt:'19:00',earliestArrivalAt:serviceDate+'T18:20:00'}],orderable:false,notice:'Provisional delivery window',road:{branchName:branch.name,minimum:0,fee:30},paymentDeadlines:{5:serviceDate+'T18:50:00'},priceEstimate:{subtotal:120,deliveryFee:30},priceStatus:'AVAILABLE'};
   }
   else if(path==='/api/storefront/delivery/accepted-quote'&&deliveryPresentation){
    const {serviceDate}=req.postDataJSON().quote;
    json={windowId:5,serviceDate,startsAt:'18:00',endsAt:'19:00',earliestArrivalAt:serviceDate+'T18:20:00',items:[{productId:1,productName:'Test sweet',subtotal:'120.00',totalAmount:'120.00'}],currency:'INR',subtotal:'120.00',taxAmount:'0.00',deliveryFee:'30.00',totalAmount:'150.00',expiresAt:new Date(await page.evaluate(()=>Date.now())+600000).toISOString(),token:'test-quote',attempt:{idempotencyKey:crypto.randomUUID(),releaseKey:crypto.randomUUID(),proof:'test-proof'}};
   }
   else if(path==='/api/menu/portion-groups')json={groups:[]};
   else if(path==='/api/menu/offers')json=[];
   else if(path==='/api/customer/identity/account')json={completedOrders:1,paidOrders:1,favouriteProductIds:[],addresses:[],preferences:{dietaryNotes:null,preferredBranchId:null}};
   else if(path==='/api/branches'){branchListRequests++;json=[branch,otherBranch,{...branch,id:3,name:"Closed branch",operational:false},{...branch,id:4,name:"Fourth branch",description:"A long branch introduction that explains the shop, food selection and collection options. ".repeat(8)}].slice(0,branchCount);}else if(path==='/api/branches/1')json=branch;else if(path==='/api/branches/2')json=otherBranch;else if(path==='/api/branches/3')json={...branch,id:3,operational:false};
   else if(/^\/api\/branches\/[12]\/discovery$/.test(path))json={overallExperience:{average:4.8,count:2},offerings:[{title:'Fresh sweets',description:'Made at this branch'}],topRatedItems:[{productId:1,name:'Gulab Jamun',imageUrl:null,average:5,count:2,reviews:[]}]};
   else if(/^\/api\/branches\/[12]\/occasion-catalogue$/.test(path))json={sweets:[sweet],boxes:[],branding:{headline:'Wedding Dhamaka',description:'Exclusive for weddings',imageUrl:null,published:true}};
   else if(path==='/api/admin/auth/me'){return route.fulfill({status:401,json:{message:'Not signed in'}});}

   return route.fulfill({json,headers:{'Access-Control-Allow-Origin':base,'Access-Control-Allow-Credentials':'true'}});
  });

  await page.goto(`${base}/occasions/branches`);await page.getByRole('heading',{name:'Choose a branch for your occasion',exact:true}).waitFor();
  await page.getByRole('button',{name:`Plan at this branch · ${branch.name}`,exact:true}).waitFor();
  assert.equal(new URL(page.url()).pathname,'/occasions/branches','stored branch does not bypass explicit occasion selection');
  assert.equal(branchListRequests,themed?2:1,'branch cards reuse supplied data; only chooser and enabled header fetch branches');
  await page.getByRole('button',{name:`Plan at this branch · ${branch.name}`,exact:true}).click();await page.waitForURL('**/occasions');
  const errors=[];page.on('pageerror',error=>errors.push(error.message));
  if(width>700&&themed){
   for(const count of [1,2,4]){
    branchCount=count;await page.goto(`${base}/branches`);await page.locator('.gokul-mobile-launch').waitFor({state:'hidden'});
    const cards=page.locator('#gokul-branches .arrival-pickup-card');await cards.nth(count-1).waitFor();assert.equal(await cards.count(),count);
    const grid=await cards.first().evaluate(node=>node.parentElement.getBoundingClientRect().toJSON());
    if(count===1){const box=await cards.first().boundingBox();assert.ok(Math.abs(box.x+box.width/2-width/2)<=2,'single desktop branch is centred');assert.ok(box.width>=700,'single branch uses a balanced wide card');}
    else {assert.ok(Math.abs(grid.x+grid.width/2-width/2)<=2,'multiple branches form a centred gallery');const a=await cards.nth(0).boundingBox(),b=await cards.nth(1).boundingBox();assert.ok(a.x+a.width+16<=b.x,'desktop columns have a clear gutter');if(count===4){const next=await cards.nth(2).boundingBox();assert.ok(next.y>=a.y+a.height+16,'four branches wrap into a second row');assert.equal(await cards.nth(2).getByRole('button').isDisabled(),true);}}
    const photo=await cards.first().locator('img').boundingBox(),copy=await cards.first().locator('.arrival-pickup-copy').boundingBox();
    assert.ok(photo.y+photo.height<=copy.y+1||photo.x+photo.width<=copy.x+1,'desktop text never overlays the photo');
    for(const card of await cards.all())assert.equal(await card.evaluate(node=>node.scrollWidth<=node.clientWidth),true,'branch content stays inside the card');
    if(process.env.SCREENSHOT_DIR){await mkdir(process.env.SCREENSHOT_DIR,{recursive:true});await page.locator('#gokul-branches').screenshot({path:`${process.env.SCREENSHOT_DIR}/desktop-branches-${count}.png`});}
   }
   branchCount=2;
  }

  const routes=[['/branches/1','.branch-home-hero'],['/menu','#gokul-product-1'],['/profile','.account-cover'],['/profile/rewards','.customer-rewards-page'],['/profile/orders','.profile-focused-route'],['/notifications','.notification-page-heading'],['/orders','h1:visible'],[width<=640&&themed?'/checkout/mobile':'/cart',width<=640&&themed?'.mobile-empty-cart':'h1:visible'],['/occasions','.occasion-hero'],['/occasions/requests','#occasion-tracker'],['/about','h1:visible'],['/careers','h1:visible'],['/cancellation-policy','h1:visible'],['/profile/privacy','h1:visible'],['/','h1:visible']];
  for(const [route,ready] of routes){
   console.log(`Checking customer design ${width}px themed=${themed} ${route}`);
   await page.goto(`${base}${route}`);await page.locator('.gokul-mobile-launch').waitFor({state:'hidden'});await page.locator(ready).first().waitFor().catch(async error=>{console.error('Customer design rendering errors',errors,await page.locator('body').innerText());throw error;});
   if(themed){
    const shell=page.locator('[data-customer-design=reference]');await shell.waitFor();
    assert.equal(await shell.evaluate(node=>getComputedStyle(node).getPropertyValue('--customer-brand').trim()),'#980c31',`${route} shares the maroon brand token`);
    if(width<=640&&!route.startsWith('/checkout/')&&route!=='/'){
     const nav=page.getByRole('navigation',{name:'Primary navigation',exact:true});assert.equal(await nav.locator('a').count(),5,`${route} has the same five navigation destinations`);
     assert.equal(await nav.evaluate(node=>getComputedStyle(node).borderRadius),'0px');
     for(const link of await nav.locator('a').all()){
      const active=await link.getAttribute('aria-current')==='page';
      assert.equal(await link.locator('svg').evaluate(node=>getComputedStyle(node).stroke),active?'rgb(152, 12, 49)':'rgb(85, 75, 80)',`${route} uses matching navigation icon colours`);
      assert.equal(await link.locator(':scope>span').first().evaluate(node=>getComputedStyle(node).backgroundColor),active?'rgb(248, 233, 237)':'rgba(0, 0, 0, 0)',`${route} uses a restrained active tint`);
     }
     assert.equal(await page.locator('.reference-wordmark').isVisible(),true,`${route} shares the wordmark`);
     assert.ok((await page.locator('.customer-site-header').boundingBox()).height<=60,`${route} keeps a compact header`);
    }
   }else assert.equal(await page.locator('[data-customer-design]').count(),0,'flag-OFF preserves the existing presentation');
   assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth),false,`${route} fits ${width}px`);
   if(['/profile/privacy','/cancellation-policy'].includes(route))assert.equal(await page.locator('main').count(),1,`${route} has a single main landmark`);
   const timing=await page.evaluate(()=>{const n=performance.getEntriesByType('navigation')[0];return n?{ttfb:Math.round(n.responseStart),domContentLoaded:Math.round(n.domContentLoadedEventEnd)}:null});
   console.log('Lab navigation timing (ms; mocked API, not field Core Web Vitals)',width,route,timing);
   if(themed&&route==='/profile'){
    const edit=page.locator('.account-cover').getByRole('button',{name:'Edit details'});
    await edit.waitFor();
    assert.ok((await edit.boundingBox()).height>=44,'profile edit action is touch sized');
    assert.equal(await edit.evaluate(n=>getComputedStyle(n).color),'rgb(152, 12, 49)','profile edit text is maroon on white');
    if(width<=640)assert.equal(await page.locator('.account-earned').count(),0,'unearned badge no longer takes space in the compact profile');
   }
   if(themed&&route==='/notifications'){
    const inbox=page.locator('.customer-notifications');
    assert.equal(await inbox.evaluate(n=>getComputedStyle(n).backgroundColor),'rgb(255, 255, 255)','notifications share the white reading surface');
   }
   if(route==='/menu'&&themed){
    const help=page.locator('.menu-standalone-help');await help.waitFor();
    assert.equal(await help.getAttribute('aria-label'),'How to order','compact help keeps an accessible name');
    assert.equal(await help.locator('..').locator('.menu-search').count(),1,'help no longer occupies a separate toolbar row');
    if(width<=640){const a=await help.boundingBox(),b=await help.locator('..').locator('.menu-search-input').boundingBox();assert.ok(a.x>=b.x+b.width-1&&Math.abs(a.y-b.y)<=8,'search and help align within a single row');assert.ok(a.width>=44);}
    assert.equal(await page.locator('.customer-branch-rating').count(),0,'no shop review duplicate inside the menu');
    assert.ok((await help.boundingBox()).height>=44,'help remains touch sized');
    const contrast=await help.evaluate(node=>{const lum=color=>color.match(/\d+/g).slice(0,3).map(Number).map(v=>{const s=v/255;return s<=.04045?s/12.92:((s+.055)/1.055)**2.4;}).reduce((sum,v,i)=>sum+v*[.2126,.7152,.0722][i],0);const style=getComputedStyle(node),a=lum(style.color),b=lum(style.backgroundColor);return (Math.max(a,b)+.05)/(Math.min(a,b)+.05);});
    assert.ok(contrast>=4.5,'visible help text has at least 4.5:1 contrast');
   }
   if(route==='/careers'&&themed){
    const action=page.getByRole('link',{name:'Meet Gokul',exact:true});
    const rect=await action.evaluate(node=>({button:node.getBoundingClientRect().toJSON(),copy:node.previousElementSibling.getBoundingClientRect().toJSON()}));
    assert.ok(rect.button.y>=rect.copy.bottom+10&&rect.button.height>=44,'careers action has reserved space below the introduction');
   }
   if(route==='/branches/1'&&themed){
    assert.equal(await page.locator('.branch-overview').count(),1);assert.equal(await page.locator('.branch-home-actions').getByRole('link',{name:/Browse menu/}).count(),1);
    await page.getByRole('heading',{name:'Your order, ready to collect',exact:true}).waitFor();
    assert.equal(await page.locator('.branch-home .gokul-product-card').count(),0,'branch home introduces the branch without ordering cards');
    assert.match(await page.getByRole('link',{name:'Get directions',exact:false}).getAttribute('href'),/Test%20address/);
    await page.getByRole('button',{name:'Branch details',exact:true}).click();await page.locator('.branch-details-facts').waitFor();
    await page.getByRole('button',{name:'Home',exact:true}).click();await page.locator('.branch-rated-grid article').waitFor();
   }
   if(process.env.SCREENSHOT_DIR&&width===390&&themed){await mkdir(process.env.SCREENSHOT_DIR,{recursive:true});await page.evaluate(()=>window.scrollTo({top:0,behavior:'instant'}));await page.waitForTimeout(500);if(route==='/branches/1')await page.screenshot({path:`${process.env.SCREENSHOT_DIR}/branch-home.png`});await page.screenshot({path:`${process.env.SCREENSHOT_DIR}/customer-${route.replaceAll('/','-')||'welcome'}.png`,fullPage:true});}
  }
  if(width===390&&themed){
   await page.goto(`${base}/branches/2`);await page.locator('.branch-overview-monogram').waitFor();
   assert.equal(await page.locator('.branch-pickup-guide').count(),0,'pickup-unavailable branches do not advertise online collection');
   await page.getByText('Contact the branch for hours',{exact:true}).waitFor();
   await page.getByText('Explore the branch · Contact us to visit',{exact:true}).waitFor();
   const cart={branchId:1,items:[{product:{id:1,name:'Test sweet',price:300,saleMode:'UNIT',available:true},quantity:1,weightGrams:null}]};
   await page.evaluate(cart=>localStorage.setItem('gokul-cart',JSON.stringify(cart)),cart);await page.reload();
   await page.getByRole('button',{name:'Browse menu · Other Gokul branch',exact:true}).click();
   const switchDialog=page.getByRole('dialog');await switchDialog.getByRole('button',{name:'Keep my cart',exact:true}).click();
   assert.deepEqual(await page.evaluate(()=>JSON.parse(localStorage.getItem('gokul-cart'))),cart,'declining a branch change preserves the cart');
   await page.getByRole('button',{name:'Browse menu · Other Gokul branch',exact:true}).click();await switchDialog.getByRole('button',{name:'Clear cart and switch',exact:true}).click();await page.waitForURL('**/menu');
   assert.equal(await page.evaluate(()=>JSON.parse(localStorage.getItem('gokul-selected-branch')).id),2);
   assert.equal(await page.evaluate(()=>JSON.parse(localStorage.getItem('gokul-cart'))?.items.length??0),0);
   await page.goto(`${base}/branches/3`);await page.getByRole('heading',{name:'Currently not operational',exact:true}).waitFor();assert.equal(await page.locator('.branch-overview').count(),0);
  }
  if(themed&&(width===390||width===1280)){
   directOrdering=true;
   await page.goto(`${base}/`);await page.locator('.customer-branch-rating').waitFor();
   const search=page.getByRole('searchbox',{name:'Search the menu'});await search.waitFor();
   assert.equal(await search.getAttribute('placeholder'),'Search the menu');
   const branchIdentity=page.getByRole('region',{name:'Ordering branch'});assert.equal(await branchIdentity.locator('.customer-branch-rating').count(),1);
   assert.equal(await branchIdentity.evaluate(node=>node.scrollWidth<=node.clientWidth),true,'branch identity fits long names');
   const rating=branchIdentity.locator('.customer-branch-rating');
   assert.equal(await rating.evaluate(n=>getComputedStyle(n).borderTopWidth),'0px','rating is a quiet inline link rather than a boxed control');
   assert.ok((await rating.boundingBox()).height>=44);
   const integratedSearch=search.locator('..');
   assert.equal(await integratedSearch.getByRole('button',{name:'Search',exact:true}).innerText(),'','search icon submits without a separate text button');
   assert.equal(await search.evaluate(n=>getComputedStyle(n).backgroundColor),'rgba(0, 0, 0, 0)','search uses one seamless surface');
   const contrast=await search.evaluate(n=>{const lum=rgb=>rgb.match(/\d+(?:\.\d+)?/g).slice(0,3).map(Number).map(v=>{const c=v/255;return c<=.04045?c/12.92:((c+.055)/1.055)**2.4;}).reduce((sum,c,i)=>sum+c*[.2126,.7152,.0722][i],0);const fg=lum(getComputedStyle(n,'::placeholder').color),bg=lum(getComputedStyle(n.parentElement).backgroundColor);return (Math.max(fg,bg)+.05)/(Math.min(fg,bg)+.05);});
   assert.ok(contrast>=4.5,'home search placeholder contrast meets 4.5:1');

   await page.goto(`${base}/profile`);
   const accountHome=page.locator('.mobile-account-back a[href="/"]');
   await accountHome.waitFor({state:'attached'});
   assert.equal(await accountHome.innerText(),'Home','the account home does not detour through legacy branch pages');
   await page.goto(`${base}/profile/addresses`);
   await page.getByRole('heading',{name:'Saved addresses',exact:true}).waitFor();
   assert.equal(await page.getByRole('textbox',{name:'Address line',exact:true}).isVisible(),true);
   assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth),false,'saved addresses fit the viewport');
   if(width===1280){
    await page.goto(`${base}/menu`);await page.locator('#gokul-product-1').waitFor();
    const branchHome=page.locator('.gokul-branch-tabs a[href="/"]');
    await branchHome.waitFor({state:'attached'});
    assert.equal(await branchHome.innerText(),'Home');
   }
   directOrdering=false;
  }
  // Exercise the editorial entrance separately: the regular home uses different CSS.
  welcomeEnabled=true;
  await page.goto(`${base}/`);await page.locator('.gokul-mobile-launch').waitFor({state:'hidden'});
  const welcomeTitle=page.locator('#gokul-arrival-title');await welcomeTitle.waitFor();
  assert.equal(await welcomeTitle.evaluate(node=>getComputedStyle(node).color),'rgb(255, 250, 240)','welcome heading stays light over the dark photo');
  assert.equal(await welcomeTitle.locator('..').locator(':scope>p').evaluate(node=>getComputedStyle(node).color),'rgb(255, 250, 240)','welcome eyebrow stays light over the dark photo');
  const photoCard=page.locator('.arrival-pickup-card').first(),fallbackCard=page.locator('.arrival-pickup-card').nth(1);
  await photoCard.locator('img').waitFor();
  await fallbackCard.locator('img').waitFor({state:'detached'});
  if(width>700&&themed){
   const copy=photoCard.locator('.arrival-pickup-copy');
   assert.equal(await copy.locator(':scope>span').first().evaluate(node=>getComputedStyle(node).color),'rgb(143, 24, 56)','desktop location label uses maroon on its light surface');
   assert.equal(await copy.locator(':scope>span').last().evaluate(node=>getComputedStyle(node).color),'rgb(255, 255, 255)','desktop branch action uses white on maroon');
   assert.equal(await fallbackCard.locator('.arrival-pickup-copy>span').first().evaluate(node=>getComputedStyle(node).color),'rgb(143, 24, 56)','fallback-card labels use maroon on the light surface');
  }
  assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth),false,'welcome fits the viewport');
  if(width===390&&themed){
   // A customer starting checkout without a location can select a saved pin, then
   // review one destination and one bill. No second setup form after acceptance.
   welcomeEnabled=false;directOrdering=true;deliveryPresentation=true;
   await page.clock.setFixedTime(new Date(today+'T06:30:00Z'));
   await page.evaluate(branch=>{
    localStorage.setItem('gokul-selected-branch',JSON.stringify(branch));
    localStorage.setItem('gokul-cart',JSON.stringify({branchId:branch.id,items:[{quantity:1,product:{id:1,name:'Test sweet',saleMode:'UNIT',price:120,categoryId:1,categoryName:'Sweets',available:true}}]}));
    sessionStorage.removeItem('gokul-storefront-settings');
   },branch);
   await page.goto(`${base}/delivery/check`);await page.locator('.gokul-mobile-launch').waitFor({state:'hidden'});
   await page.getByRole('button',{name:/Home Sample house/}).click();
   await page.getByRole('button',{name:'Check delivery estimate'}).click();
   await page.getByRole('button',{name:'Confirm address & pay'}).waitFor();
   const destination=page.getByRole('region',{name:'Your cart'}).getByText('Sample house, Main Road',{exact:true});
   await destination.waitFor();
   assert.equal(await page.getByRole('region',{name:'Where should we deliver?'}).isVisible(),false,'accepted checkout replaces repeated location setup');
   assert.equal(await page.getByRole('link',{name:'Change address',exact:true}).isVisible(),true,'confirmed address remains editable');
   assert.equal(await page.getByRole('button',{name:'Confirm address & pay'}).count(),1);
   assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth),false);
   if(process.env.SCREENSHOT_DIR){await page.screenshot({path:`${process.env.SCREENSHOT_DIR}/customer-delivery-reviewed.png`,fullPage:true});}
  }
  assert.deepEqual(errors,[]);await context.close();console.log(`Customer design ${width}px enabled=${themed}: 15 routes and editorial welcome passed`);
 }
}finally{await browser.close();}
