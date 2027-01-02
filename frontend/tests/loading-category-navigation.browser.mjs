import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
const {chromium}=createRequire(import.meta.url)(process.env.PLAYWRIGHT_MODULE??'playwright');
async function waitForMockRequest(started,label){
 let timer;
 try{await Promise.race([started,new Promise((_,reject)=>{timer=setTimeout(()=>reject(new Error(`${label} request did not start within 15 seconds`)),15000);})]);}
 finally{clearTimeout(timer);}
}
async function assertCategoryPanel(page,sheet){
 const body=sheet.locator('.mobile-menu-suggestion-body'),close=sheet.getByRole('button',{name:'Close',exact:true});
 assert.equal(await body.evaluate(n=>getComputedStyle(n).backgroundColor),'rgb(16, 17, 20)','category list keeps its dark surface');
 assert.equal(await sheet.evaluate(n=>getComputedStyle(n).backgroundColor),'rgba(0, 0, 0, 0)','no opaque strip behind the Close toggle');
 const buttons=sheet.locator('nav button');
 for(const button of await buttons.all())assert.ok(['rgb(248, 246, 247)','rgb(255, 255, 255)'].includes(await button.evaluate(n=>getComputedStyle(n).color)),'category labels stay readable on dark background');
 const first=buttons.first();await page.keyboard.press('ArrowDown');await first.focus();assert.equal(await first.evaluate(n=>n===document.activeElement),true);assert.equal(await first.evaluate(n=>getComputedStyle(n).outlineColor),'rgb(255, 225, 160)');
 const trigger=await page.locator('.menu-floating-category-trigger').evaluate(n=>{const r=n.getBoundingClientRect();return {x:r.x,y:r.y,width:r.width,height:r.height};}),toggle=await close.boundingBox();
 assert.ok(Math.abs(trigger.x-toggle.x)<2&&Math.abs(trigger.y-toggle.y)<2,'Close occupies the Categories anchor');
 assert.ok(Math.abs(trigger.width-toggle.width)<2&&Math.abs(trigger.height-toggle.height)<2,'Close matches the trigger dimensions');
 const bounds=await body.boundingBox();assert.ok(bounds.y>=0&&bounds.y+bounds.height<=toggle.y-8,'list stays above Close within the viewport');
 const label=buttons.nth(1).locator('span').first(),original=await label.textContent();
 await label.evaluate(n=>n.textContent='Traditional sweets and celebration gift assortments for the whole family');
 const name=await label.boundingBox(),count=await buttons.nth(1).locator('span').last().boundingBox();assert.ok(name.x+name.width<=count.x-8,'long category names never overlap item counts');
 assert.equal(await sheet.evaluate(n=>n.scrollWidth<=n.clientWidth),true,'category panel never scrolls sideways');
 await label.evaluate((n,text)=>n.textContent=text,original);
}
const base=process.env.BROWSER_BASE??'http://127.0.0.1:3311',date=new Intl.DateTimeFormat('en-CA',{timeZone:'Asia/Kolkata'}).format(new Date(Date.now()+86400000));
const branch={id:1,name:'Main branch',active:true,operational:true,pickupAvailable:true};
const product=(id,name,categoryId,categoryName,price)=>({id,name,categoryId,categoryName,price,available:true,saleMode:'UNIT',description:'Prepared for your pickup.',imageUrl:'/arrival-mithai.webp'});
const sweets=[product(1,'Rasgulla',1,'Sweets',15),{...product(2,'Gulab Jamun',1,'Sweets',500),saleMode:'WEIGHT',minimumWeightGrams:250,weightStepGrams:50}],dairy=[product(3,'Dahi 200 g',2,'Dairy',25),product(4,'Dahi 400 g',2,'Dairy',50),product(5,'Dahi 1 kg',2,'Dairy',120),product(6,'Dahi 5 kg',2,'Dairy',550)],snacks=[product(7,'Butter biscuits',3,'Snacks',40),product(8,'Namkeen',3,'Snacks',60)],products=[...sweets,...dairy,...snacks];
const groups=[{key:'dahi',title:'Dahi',choices:dairy.map(p=>({productId:p.id,label:p.name.replace('Dahi ','')+' pack'}))}],slot={id:1,branchId:1,slotDate:date,startTime:'18:00:00',endTime:'19:00:00',active:true,remainingCapacity:20,priorityEnabled:false};
const browser=await chromium.launch({headless:true});
try{for(const [width,themed] of [[320,true],[390,true],[640,true],[1280,true],[390,false]]){const outcome="populated";
 const context=await browser.newContext({viewport:{width,height:900},serviceWorkers:'block',reducedMotion:width===640?'reduce':'no-preference'}),page=await context.newPage();page.setDefaultTimeout(15000);let holdBranch=true,holdMenu=true,releaseBranch,releaseMenu;let branchRequested,menuRequested;
 const branchGate=new Promise(resolve=>releaseBranch=resolve),menuGate=new Promise(resolve=>releaseMenu=resolve);
 const branchStarted=new Promise(resolve=>branchRequested=resolve),menuStarted=new Promise(resolve=>menuRequested=resolve);
 let blockRasgulla=false,delay=false,releaseOffers,releasePairings;let pairingOutcome=outcome;const offersGate=new Promise(resolve=>releaseOffers=resolve),pairingsGate=new Promise(resolve=>releasePairings=resolve);const errors=[];page.on('pageerror',e=>errors.push(e.message));
 const headers={'Access-Control-Allow-Origin':base,'Access-Control-Allow-Credentials':'true','Access-Control-Allow-Methods':'GET,POST,OPTIONS','Access-Control-Allow-Headers':'content-type'};
 await context.route('**/api/**',async route=>{const path=new URL(route.request().url()).pathname;let json=[];
  if(route.request().method()==='OPTIONS')return route.fulfill({status:204,headers});
  if(path==='/api/storefront/features')json={futuristicStorefrontV2:themed,checkoutExperienceV2:themed,contextualStorefrontV2:true,simplifiedCheckout:true,acceptedCheckoutQuote:true,branchExperience:true,smartAvailability:true,pickupAddOns:true,reviews:true,notificationInbox:true,today:date,futureOrderingDays:30};
  else if(path==='/api/branches')json=[branch];else if(path==='/api/branches/1'){branchRequested();if(holdBranch)await branchGate;json=branch;}
  else if(path==='/api/menu'){menuRequested();if(holdMenu)await menuGate;json=[{id:1,name:'Sweets',products:sweets},{id:2,name:'Dairy',products:dairy},{id:3,name:'Snacks',products:snacks}];}
  else if(path==='/api/menu/offers'){await offersGate;if(outcome==='failed')return route.fulfill({status:503,json:{message:'Unavailable'},headers});json=outcome==='empty'?[]:[{rebateId:3,code:'PUBLIC20',name:'Public offer',description:'Standard pickup',rebateType:'FIXED_AMOUNT',rebateValue:20,minimumOrderAmount:200,maximumDiscountAmount:null,tiers:[]}];}else if(path==='/api/menu/portion-groups')json={version:1,groups};
  else if(path==='/api/storefront/customer-identity')json={enabled:true};else if(path==='/api/customer/identity/me')json={authenticated:true,name:'Vivek',phone:'+919876543210'};
  else if(path.endsWith('/availability')){if(delay)await new Promise(r=>setTimeout(r,1500));json={today:date,maximumDate:date,dates:[{date,available:true,items:products.map(p=>({productId:p.id,available:p.id!==6&&!(p.id===1&&blockRasgulla),code:p.id===6?'NO_INVENTORY':p.id===1&&blockRasgulla?'QUANTITY_TOO_LARGE':null})),slots:[{slot,normalAvailable:true,priorityAvailable:false,issues:[]}]}]};}
  else if(path==='/api/menu/pickup-addons'){await pairingsGate;if(pairingOutcome==='failed')return route.fulfill({status:503,json:{message:'Unavailable'},headers});json=pairingOutcome==='empty'?[]:[snacks[0],dairy[1],dairy[0],sweets[1]].map(product=>({product,weightGrams:product.saleMode==='WEIGHT'?250:null,portionPrice:product.saleMode==='WEIGHT'?125:product.price,portionTotal:product.saleMode==='WEIGHT'?125:product.price,reason:'Something extra',slotVerified:true,includesTax:true}));}else if(path==='/api/menu/pickup-addons/check')json={orderable:true};
  await route.fulfill({json,headers}).catch(()=>{});
 });
 await context.addInitScript(({branch,date,slot})=>{localStorage.setItem('gokul-selected-branch',JSON.stringify(branch));localStorage.setItem('gokul-pickup-intent',JSON.stringify({branchId:1,date}));localStorage.setItem('gokul-selected-pickup-slot',JSON.stringify({date,slot,pickupType:'NORMAL'}));},{branch,date,slot});

 await page.addInitScript(()=>{
  // Observe the opening in the page itself, even if a busy CI runner does not
  // return from navigation before the short-lived splash closes.
  const observer=new MutationObserver(()=>{
   const n=document.querySelector('.gokul-mobile-launch[open]');
   if(!n)return;
   const logo=n.querySelector('.brand-loading-wordmark');
   if(!logo)return;
   window.__testLaunchSnapshot={food:n.querySelectorAll('.gokul-launch-food svg').length,gradient:getComputedStyle(n,'::after').backgroundImage,
    artwork:n.querySelector('.brand-backdrop').getAttribute('aria-hidden'),fits:n.scrollWidth<=n.clientWidth,
    sweetAnimation:getComputedStyle(n.querySelector('.launch-sweet')).animationName,
    logoColor:getComputedStyle(logo).color,logoAnimation:getComputedStyle(logo.querySelector('strong')).animationName};
   observer.disconnect();
  });
  observer.observe(document,{subtree:true,childList:true,attributes:true,attributeFilter:['open']});
  if(location.pathname==='/menu'){
   history.replaceState({...history.state,gokulLaunchRetry:{url:location.href,attempt:2},testHistoryState:'keep'},"");
  }
 });
 releaseOffers();releasePairings();
 await page.goto(`${base}/menu`);
 await page.locator('.gokul-mobile-launch[data-launch-initialized="true"]').waitFor({state:'attached'});
 assert.deepEqual(await page.evaluate(()=>[history.state?.gokulLaunchRetry??null,history.state?.testHistoryState]),[null,'keep'],'successful launch clears only the spent retry count');
 if(width<=640){
  const launch=await (await page.waitForFunction(()=>window.__testLaunchSnapshot)).jsonValue();
  assert.equal(launch.food,3,'launch cycles through food illustrations');
  assert.match(launch.gradient,/113, 9, 44/,'launch uses the burgundy gradient');
  assert.equal(launch.artwork,'true');
  assert.equal(launch.fits,true);
  if(width===640)assert.equal(launch.sweetAnimation,'none','reduced motion keeps a static illustration');
  assert.equal(launch.logoColor,'rgb(255, 241, 215)');
  if(width===640)assert.equal(launch.logoAnimation,'none');
  if(process.env.SCREENSHOT_DIR&&await page.locator('.gokul-mobile-launch[open]').isVisible())await page.screenshot({path:`${process.env.SCREENSHOT_DIR}/colour-launch-${width}.png`});
 }
 await page.locator('.gokul-mobile-launch').waitFor({state:'hidden'});
 await page.locator('.customer-brand-loading .brand-loading-wordmark').waitFor();
 assert.equal(await page.locator('.customer-brand-loading .brand-loading-wordmark').evaluate(n=>getComputedStyle(n).color),'rgb(152, 12, 49)');

 const loader=page.locator('.customer-brand-loading').first();
 assert.match(await loader.evaluate(n=>getComputedStyle(n).backgroundImage),/gradient/,'page loader keeps its colourful surface before feature discovery');
 assert.equal(await loader.locator('.brand-backdrop').getAttribute('aria-hidden'),'true');
 assert.ok(await loader.evaluate(n=>Math.abs(n.querySelector('.brand-backdrop').getBoundingClientRect().width-n.clientWidth)<2),'artwork spans the entire loader at every viewport');
 assert.equal(await loader.getAttribute('aria-busy'),'true');
 assert.equal(await loader.locator('[role=progressbar]').count(),0,'no fabricated determinate progress');
 if(process.env.SCREENSHOT_DIR)await page.screenshot({path:`${process.env.SCREENSHOT_DIR}/colour-loading-${width}.png`});
 await waitForMockRequest(branchStarted,"Branch");holdBranch=false;releaseBranch();
 await page.locator('.customer-menu-loading').waitFor();
 if(themed){
  const status=page.locator('.menu-inline-loading');await status.waitFor();
  assert.equal(await status.getAttribute('role'),'status');
  assert.equal(await page.locator('.product-skeleton-grid').first().getAttribute('aria-hidden'),'true');
  assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth),false,'loading menu fits the viewport');
  if(width===640)assert.equal(await page.locator('.product-skeleton-grid .animate-pulse').first().evaluate(n=>getComputedStyle(n).animationName),'none');
 }
 await waitForMockRequest(menuStarted,"Menu");holdMenu=false;releaseMenu();await page.locator('#gokul-product-1').waitFor();
 const floating=page.getByRole('button',{name:'Categories',exact:true});
 if(width<=640&&themed){
  await floating.waitFor();
  await page.locator('#menu-offers-open').click();const offers=page.getByRole('dialog',{name:'Offers & savings',exact:true});
  await offers.getByText('Public offer',{exact:true}).waitFor();assert.equal(await offers.locator('.menu-offer-name svg').count(),1);
  await offers.getByRole('button',{name:'Close ×',exact:true}).click();
  await page.locator('#gokul-product-1').getByRole('button',{name:'Add Rasgulla to cart',exact:true}).click();await page.locator('.gokul-floating-cart').waitFor();
  await page.waitForFunction(()=>{const f=document.querySelector('.menu-floating-category-trigger').getBoundingClientRect(),c=document.querySelector('.gokul-floating-cart').getBoundingClientRect();return f.bottom<=c.top-4;});
  assert.equal(await page.locator('.gokul-floating-cart>a').evaluate(n=>getComputedStyle(n).backgroundColor),'rgb(152, 12, 49)');
  const cart=await page.evaluate(()=>localStorage.getItem('gokul-cart'));
  await page.getByRole('button',{name:'Clear cart',exact:true}).click();
  const clearDialog=page.getByRole('dialog',{name:'Clear cart?',exact:true});await clearDialog.waitFor();
  assert.ok((await clearDialog.boundingBox()).height<400,'clear confirmation remains compact');
  const clearBounds=await page.getByRole('button',{name:'Clear cart',exact:true}).boundingBox(),actionBounds=await page.locator('.reference-cart-action').boundingBox();
  assert.ok(actionBounds.x+actionBounds.width<=clearBounds.x,'delete icon does not overlap view cart');
  await clearDialog.getByRole('button',{name:'No, keep cart',exact:true}).click();
  assert.equal(await page.evaluate(()=>localStorage.getItem('gokul-cart')),cart,'cancelling clear preserves the cart');
  await page.getByRole('button',{name:'Clear cart',exact:true}).click();await page.keyboard.press('Escape');await clearDialog.waitFor({state:'hidden'});
  assert.equal(await page.getByRole('button',{name:'Clear cart',exact:true}).evaluate(n=>n===document.activeElement),true);

  await page.evaluate(()=>window.scrollTo({top:document.documentElement.scrollHeight,behavior:'instant'}));
  await floating.click();let sheet=page.getByRole('dialog',{name:'Jump to a category',exact:true});await sheet.waitFor();
  const close=sheet.getByRole('button',{name:'Close',exact:true});await close.waitFor();await assertCategoryPanel(page,sheet);
  const navBounds=await sheet.locator('nav').boundingBox(),closeBounds=await close.boundingBox();assert.ok(navBounds.y+navBounds.height<=closeBounds.y,'category choices open above the Close toggle');
  await close.click();await sheet.waitFor({state:'hidden'});await floating.click();await sheet.waitFor();
  assert.ok((await sheet.boundingBox()).width<width,'category panel has side margins');
  if(process.env.SCREENSHOT_DIR)await page.screenshot({path:`${process.env.SCREENSHOT_DIR}/category-panel-${width}.png`});
  await page.keyboard.press('Escape');await sheet.waitFor({state:'hidden'});
  await page.waitForFunction(()=>document.activeElement?.classList.contains('menu-floating-category-trigger'));
  const y=await page.evaluate(()=>scrollY);await floating.click();
  await sheet.getByRole('button',{name:/Dairy/}).click();await page.locator('#gokul-product-3').waitFor();
  assert.equal(await page.locator('#gokul-product-1').count(),0);assert.equal(await page.locator('#gokul-product-7').count(),0);
  await page.waitForFunction(()=>{const n=document.querySelector('#menu-category-2');return n&&n.getBoundingClientRect().top>=52&&n.getBoundingClientRect().top<innerHeight/2;});
  assert.equal(await page.evaluate(()=>localStorage.getItem('gokul-cart')),cart);
  assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth),false);
  if(process.env.SCREENSHOT_DIR)await page.screenshot({path:`${process.env.SCREENSHOT_DIR}/floating-categories-${width}.png`});
  await floating.click();await sheet.getByRole('button',{name:/^All items\s*\d+$/}).click();await page.locator('#gokul-product-7').waitFor();
  await page.locator('#gokul-menu-search').fill('No such item');await page.getByText('No matching items',{exact:true}).waitFor();
  await floating.click();await sheet.getByRole('button',{name:/Sweets/}).click();await page.locator('#gokul-product-1').waitFor();assert.equal(await page.locator('#gokul-menu-search').inputValue(),'');
  await page.getByRole('button',{name:'Clear cart',exact:true}).click();
  if(process.env.SCREENSHOT_DIR)await page.screenshot({path:`${process.env.SCREENSHOT_DIR}/clear-cart-${width}.png`});
  await page.getByRole('dialog',{name:'Clear cart?',exact:true}).getByRole('button',{name:'Yes, clear cart',exact:true}).click();
  await page.locator('.gokul-floating-cart').waitFor({state:'hidden'});
  await page.waitForFunction(()=>document.activeElement?.id==='gokul-menu-search');
  assert.equal(await page.evaluate(()=>JSON.parse(localStorage.getItem('gokul-cart'))?.items.length??0),0,'confirmation clears persisted cart');
  assert.equal(new URL(page.url()).pathname,'/menu','clear cart stays on the menu');
  await page.reload();await page.locator('#gokul-product-1').waitFor();assert.equal(await page.locator('.gokul-floating-cart').count(),0,'cleared cart stays empty after reload');
  await page.locator('.customer-bottom-navigation a[data-nav-icon=home]').click();await page.waitForURL('**/branches/1');await page.locator('.branch-overview').waitFor();assert.equal(await page.locator('.gokul-mobile-launch').isVisible(),false,'route changes do not replay launch');
  console.log(`Loading/category ${width}px: slow loads, offer icons, cart separation, Escape/focus, exact category, All, search recovery and navigation passed (${y}px scroll)`);
 }else if(themed){
  await page.locator('#gokul-product-1').getByRole('button',{name:'Add Rasgulla to cart',exact:true}).click();await page.locator('.gokul-floating-cart').waitFor();
  await page.waitForFunction(()=>{const f=document.querySelector('.menu-floating-category-trigger').getBoundingClientRect(),c=document.querySelector('.gokul-floating-cart').getBoundingClientRect();return f.bottom<=c.top-4;});
  const cart=await page.evaluate(()=>localStorage.getItem('gokul-cart'));
  await floating.click();const sheet=page.getByRole('dialog',{name:'Jump to a category',exact:true});await sheet.waitFor();await assertCategoryPanel(page,sheet);
  await sheet.getByRole('button',{name:/Dairy/}).click();await page.locator('#gokul-product-3').waitFor();assert.equal(await page.locator('#gokul-product-1').count(),0);
  await page.waitForFunction(()=>{const n=document.querySelector('#menu-category-2');return n&&n.getBoundingClientRect().top>=52&&n.getBoundingClientRect().top<innerHeight/2;});
  await floating.click();await sheet.getByRole('button',{name:/^All items\s*\d+$/}).click();await page.locator('#gokul-product-1').waitFor();
  assert.equal(await page.evaluate(()=>localStorage.getItem('gokul-cart')),cart);
  console.log(`Loading/category ${width}px: desktop dock separation, exact category, All and cart preservation passed`);
  }else{
  await page.locator('#gokul-product-1').getByRole('button',{name:'Add Rasgulla to cart',exact:true}).click();await page.locator('.gokul-floating-cart').waitFor();
  const clear=page.getByRole('button',{name:'Clear cart',exact:true});
  const bounds=await clear.boundingBox();assert.ok(bounds.width>=44&&bounds.height>=44,'flag-OFF clear cart has an accessible touch target');
  assert.equal(await clear.evaluate(n=>getComputedStyle(n).position),'absolute');
  const before=await page.evaluate(()=>localStorage.getItem('gokul-cart'));
  await clear.click();const dialog=page.getByRole('dialog',{name:'Clear cart?',exact:true});await dialog.waitFor();
  assert.equal(await dialog.evaluate(n=>getComputedStyle(n).borderRadius),'24px');
  assert.ok((await dialog.boundingBox()).height<400);
  if(process.env.SCREENSHOT_DIR)await page.screenshot({path:`${process.env.SCREENSHOT_DIR}/clear-cart-flag-off.png`});
  await dialog.getByRole('button',{name:'No, keep cart',exact:true}).click();assert.equal(await page.evaluate(()=>localStorage.getItem('gokul-cart')),before);
  await clear.click();await dialog.getByRole('button',{name:'Yes, clear cart',exact:true}).click();await page.locator('.gokul-floating-cart').waitFor({state:'hidden'});
  await page.waitForFunction(()=>document.activeElement?.id==='gokul-menu-search');
  assert.equal(await page.evaluate(()=>JSON.parse(localStorage.getItem('gokul-cart'))?.items.length??0),0);
  assert.equal(new URL(page.url()).pathname,'/menu');
  assert.equal(await floating.count(),0);console.log(`Loading ${width}px enabled=${themed}: shared brand; ordering layout preserved`);}
 assert.deepEqual(errors,[]);await context.close();
 }}finally{await browser.close();}
