import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
const {chromium}=createRequire(import.meta.url)(process.env.PLAYWRIGHT_MODULE??'playwright');
const browser=await chromium.launch({headless:true}),base=process.env.BROWSER_BASE??'http://127.0.0.1:3311';
try {
 for(const width of [320,390,1280]) {
  const context=await browser.newContext({viewport:{width,height:900},serviceWorkers:'block',reducedMotion:'reduce'}),page=await context.newPage();
  let gateway=true;
  const branches=[1,2,3].map(id=>({id,name:`Test branch ${id}`,code:`TEST${id}`,active:true,operational:true,pickupAvailable:true,address:'Test pickup address'}));
  const errors=[];page.on('pageerror',error=>errors.push(error.message));
  await context.addInitScript(()=>{localStorage.setItem('gokul-ordering-tour:v1','seen');localStorage.setItem('gokul-social-follow-popup-seen','true');});
  await context.route('**/api/**',async route=>{
   const path=new URL(route.request().url()).pathname;
   const headers={'Access-Control-Allow-Origin':base,'Access-Control-Allow-Credentials':'true','Access-Control-Allow-Headers':'content-type','Access-Control-Allow-Methods':'GET,POST,OPTIONS'};
   if(route.request().method()==='OPTIONS')return route.fulfill({status:204,headers});
   let json=[];
   if(path==='/api/storefront/features')json={customerHomeV2:!gateway,preHomeIntentGateway:gateway,futuristicStorefrontV2:true,checkoutExperienceV2:true,contextualStorefrontV2:true,branchExperience:true};
   else if(path==='/api/storefront/customer-identity')json={enabled:false,guestCheckoutEnabled:true};
   else if(path==='/api/customer/identity/me')json={authenticated:false};
   else if(path==='/api/branches')json=branches;
   else if(/^\/api\/branches\/\d+$/.test(path))json=branches.find(branch=>path.endsWith(`/${branch.id}`));
   else if(path==='/api/menu')json=[{id:7,name:'Sweets',products:[]}];
   return route.fulfill({json,headers});
  });
  const links=page.getByRole('link',{name:'Order food',exact:true});
  const atBranches=()=>page.waitForFunction(()=>{const rect=document.getElementById('gokul-branches')?.getBoundingClientRect();return rect&&scrollY>100&&rect.top<innerHeight*.6&&rect.bottom>0;});
  await page.goto(base);await page.locator('.gokul-mobile-launch').waitFor({state:'hidden'});await page.getByRole('link',{name:'Scroll to explore'}).click();await atBranches();assert.equal(await page.locator('.home-quick-actions').count(),0,'a first visit has no selected-branch panel');await page.evaluate(()=>window.scrollTo({top:0,behavior:'instant'}));await links.last().click();
  await page.waitForURL('**/branches');await atBranches();
  const historyLength=await page.evaluate(()=>history.length);
  let checked=0;
  for(const link of await links.all()) {
   if(!await link.isVisible())continue;
   for(let attempt=0;attempt<2;attempt++) {
    await page.evaluate(()=>window.scrollTo({top:0,behavior:'instant'}));await page.waitForFunction(()=>scrollY===0);
    await link.click();await atBranches();
    assert.equal(new URL(page.url()).pathname,'/branches');
    assert.equal(await page.evaluate(()=>history.length),historyLength,'repeat clicks scroll without extra history entries');
   }
   checked++;
  }
  assert.ok(checked>0);if(width===1280)assert.equal(checked,2,'both navigation and hero actions work');
  assert.equal(await page.evaluate(()=>localStorage.getItem('gokul-selected-branch')),null,'scrolling never chooses a branch');
  gateway=false;
  await page.goto(base);
  const home=page.locator('.gokul-editorial-home');
  await home.getByRole('heading',{name:'What are you craving?'}).waitFor();
  await page.locator('.gokul-mobile-launch').waitFor({state:'hidden'});
  assert.equal(await page.locator('.gokul-arrival').count(),0);
  await home.getByRole('button',{name:/Select a branch/}).click();
  await home.getByRole('button',{name:/Test branch 1/}).click();
  const sweets=home.getByRole('link',{name:'Sweets',exact:true});
  await sweets.waitFor();
  assert.equal(new URL(page.url()).pathname,'/','choosing a branch on Home stays on the storefront');
  await sweets.click();
  await page.waitForURL('**/menu?category=7');
  assert.equal(await page.locator('.customer-bottom-navigation [data-nav-icon=home]').getAttribute('href'),'/');
  await page.reload();
  assert.equal(await page.evaluate(()=>JSON.parse(localStorage.getItem('gokul-selected-branch')).id),1);

  await page.goto(`${base}/branches`);
  await page.locator('.gokul-mobile-launch').waitFor({state:'hidden'});
  await page.getByRole('button',{name:'Browse menu · Test branch 2',exact:true}).click();
  await page.waitForURL('**/menu');
  assert.equal(await page.evaluate(()=>JSON.parse(localStorage.getItem('gokul-selected-branch')).id),2);

  await page.evaluate(()=>localStorage.removeItem('gokul-selected-branch'));
  await page.goto(`${base}/menu?category=7`);
  await page.locator('.gokul-mobile-launch').waitFor({state:'hidden'});
  const pickup=page.getByRole('heading',{name:'Select your pickup branch'}).locator('..');
  await pickup.getByRole('button',{name:/Select a branch/}).click();
  await pickup.getByRole('button',{name:/Test branch 3/}).click();
  await pickup.waitFor({state:'detached'});
  assert.equal(new URL(page.url()).search,'?category=7','in-place selection preserves the category deep link');
  assert.deepEqual(errors,[]);
  await context.close();
  console.log(`PASS: legacy entrance and direct ordering at ${width}px`);
 }
} finally {await browser.close();}
