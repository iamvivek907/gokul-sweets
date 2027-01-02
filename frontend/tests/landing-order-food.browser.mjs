import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
const {chromium}=createRequire(import.meta.url)(process.env.PLAYWRIGHT_MODULE??'playwright');
const browser=await chromium.launch({headless:true}),base=process.env.BROWSER_BASE??'http://127.0.0.1:3311';
const contrastFor=locator=>locator.evaluate(element=>{
 const luminance=color=>{
  const channels=color.match(/\d+/g).slice(0,3).map(value=>Number(value)/255);
  return channels.reduce((sum,value,index)=>sum+[0.2126,0.7152,0.0722][index]
   *(value<=0.04045?value/12.92:((value+0.055)/1.055)**2.4),0);
 };
 const style=getComputedStyle(element);
 const text=luminance(style.color),background=luminance(style.backgroundColor);
 return (Math.max(text,background)+0.05)/(Math.min(text,background)+0.05);
});
try {
 for(const width of [320,390,768,1280]) {
  const context=await browser.newContext({viewport:{width,height:900},serviceWorkers:'block',reducedMotion:'reduce'}),page=await context.newPage();
  let gateway=true;
  let deliveryMode="area";
  const branches=[1,2,3,4].map(id=>({id,name:`Test branch ${id}`,code:`TEST${id}`,active:true,operational:id!==4,pickupAvailable:id!==4,address:'Test pickup address',openingTime:'09:00:00',closingTime:'21:00:00'}));
  const errors=[];page.on('pageerror',error=>errors.push(error.message));
  await context.addInitScript(()=>{localStorage.setItem('gokul-ordering-tour:v1','seen');localStorage.setItem('gokul-social-follow-popup-seen','true');});
  await context.route('**/api/**',async route=>{
   const {pathname:path,searchParams}=new URL(route.request().url());
   const headers={'Access-Control-Allow-Origin':base,'Access-Control-Allow-Credentials':'true','Access-Control-Allow-Headers':'content-type','Access-Control-Allow-Methods':'GET,POST,OPTIONS'};
   if(route.request().method()==='OPTIONS')return route.fulfill({status:204,headers});
   let json=[];
   if(path==='/api/storefront/features')json={customerHomeV2:!gateway,preHomeIntentGateway:gateway,futuristicStorefrontV2:true,checkoutExperienceV2:true,contextualStorefrontV2:true,branchExperience:true,deliveryLocalityCheck:deliveryMode!=="off",deliveryAddressBoundaries:deliveryMode==="map",deliveryCheckout:deliveryMode==="map"};
   else if(path==='/api/storefront/customer-identity')json={enabled:false,guestCheckoutEnabled:true};
   else if(path==='/api/customer/identity/me')json={authenticated:false};
   else if(path==='/api/branches')json=branches;
   else if(/^\/api\/branches\/\d+$/.test(path))json=branches.find(branch=>path.endsWith(`/${branch.id}`));
   else if(path==='/api/menu') {
    const categories=[{id:41,name:'Cold Drinks'},{id:19,name:'Biscuits'},{id:9,name:'Thali'},{id:27,name:'Sugar Free Sweets'},{id:51,name:'Chocolates & Confectionery'},{id:34,name:'Namkeen & Chips'}];
    if(searchParams.get('branchId')==='3') {
     categories.find(category=>category.id===27).id=28;
     categories.push({id:10,name:'Pizza'},{id:11,name:'Burgers'});
    }
    else categories.push({id:7,name:'Sweets'},{id:8,name:'Restaurant'});
    json=categories.map(category=>({...category,products:[{
     id:100+category.id,name:`${category.name} sample`,price:120,available:true,vegetarian:true,
     categoryId:category.id,categoryName:category.name,saleMode:'UNIT'
    }]}));
   }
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
  assert.equal(await home.getByRole('link',{name:'Explore delivery by area'}).getAttribute('href'),'/delivery/check');
  assert.equal(await home.getByRole('link',{name:'Order for later'}).getAttribute('href'),'/menu');
  if(width===390) {
   deliveryMode="off";
   await page.reload();
   await home.getByRole('heading',{name:'What are you craving?'}).waitFor();
   assert.equal(await home.getByRole('link',{name:'Explore delivery by area'}).count(),0);
   assert.equal(await home.getByRole('link',{name:/Where should we deliver/}).count(),0);
   deliveryMode="map";
   await page.reload();
   await home.getByRole('heading',{name:'What are you craving?'}).waitFor();
   assert.equal(await home.getByRole('link',{name:/Where should we deliver/}).count(),0,'pickup must not prompt for delivery address');
   assert.equal(await home.getByRole('link',{name:'Delivery',exact:true}).getAttribute('href'),'/delivery/check?location=1&from=home');
   assert.equal(await home.locator('[data-fulfilment-layout=home] [aria-current=true]').innerText(),'Pickup');
   assert.ok((await home.getByRole('link',{name:'Delivery',exact:true}).boundingBox()).height>=44);
   await page.goto(`${base}/menu`);
   await page.locator('[data-fulfilment-layout=context]').waitFor();
   assert.equal(await page.getByRole('region',{name:'Ordering method'}).getByRole('link',{name:'Delivery',exact:true}).getAttribute('href'),'/delivery/check?location=1');
   await page.goto(`${base}/orders`);
   await page.getByRole('heading',{name:'My Orders',exact:true}).waitFor();
   assert.equal(await page.locator('.storefront-fulfilment,.ux-checkout-mode,.ux-checkout-context').count(),0,'order history never offers a mode switch');
   await page.goto(base);
   assert.equal(await home.getByRole('link',{name:'Explore delivery by area'}).count(),0);
   deliveryMode="area";
   await page.reload();
   await home.getByRole('heading',{name:'What are you craving?'}).waitFor();
  }
  await page.locator('.gokul-mobile-launch').waitFor({state:'hidden'});
  assert.equal(await page.locator('.gokul-arrival').count(),0);
  const contrast=await contrastFor(home.getByRole('link',{name:'Order Now',exact:true}));
  assert.ok(contrast>=4.5,`Order Now contrast at ${width}px was ${contrast.toFixed(2)}:1`);
  await home.getByRole('button',{name:/Select a branch/}).click();
  await home.getByRole('button',{name:/Test branch 1/}).click();
  const sweets=home.getByRole('link',{name:'Sweets',exact:true});
  await sweets.waitFor();
  for (const [name,id] of [['Sweets',7],['Restaurant',8],['Namkeen & Chips',34],['Biscuits',19],['Chocolates & Confectionery',51]]) {
   assert.equal(await home.getByRole('link',{name,exact:true}).getAttribute('href'),`/menu?category=${id}`);
  }
  assert.equal(await home.getByRole('link',{name:'Sugar Free Sweets',exact:true}).getAttribute('href'),'/menu?category=27');
  const layout=await home.evaluate(element=>{
   const location=element.firstElementChild.getBoundingClientRect();
   const categories=element.querySelector('section').getBoundingClientRect();
   return {locationLeft:location.left,categoriesLeft:categories.left,categoriesRight:categories.right,
    viewport:document.documentElement.clientWidth,pageWidth:document.documentElement.scrollWidth};
  });
  assert.ok(Math.abs(layout.locationLeft-layout.categoriesLeft)<=1,'branch control and category section share a gutter');
  assert.ok(layout.categoriesRight<=layout.viewport+1,'category section fits the viewport');
  assert.ok(layout.pageWidth<=layout.viewport+1,'storefront does not overflow the viewport');
  assert.equal(new URL(page.url()).pathname,'/','the inline branch picker stays on Home');
  const headerPicker=page.locator('header .future-branch-control button[popovertarget]');
  await headerPicker.click();
  await page.locator('[popover]:popover-open').getByRole('button',{name:/Test branch 3/}).click();
  await home.getByRole('link',{name:'Pizza',exact:true}).waitFor();
  assert.equal(new URL(page.url()).pathname,'/','the header branch picker stays on Home');
  assert.equal(await page.evaluate(()=>JSON.parse(localStorage.getItem('gokul-selected-branch')).id),3);
  for(const [name,id] of [['Sugar Free Sweets',28],['Thali',9],['Pizza',10],['Burgers',11]]) {
   assert.equal(await home.getByRole('link',{name,exact:true}).getAttribute('href'),`/menu?category=${id}`);
  }
  assert.equal(await sweets.count(),0,'a narrow sweets category keeps its own label');
  assert.equal(await home.getByRole('link',{name:'Restaurant',exact:true}).count(),0,'an individual meal category does not claim to be the full restaurant menu');
  await headerPicker.click();
  await page.locator('[popover]:popover-open').getByRole('button',{name:/Test branch 1/}).click();
  await sweets.waitFor();
  if (width === 390) {
   const search = home.getByRole('search', {name: ''});
   await search.getByRole('searchbox', {name: 'Search the menu'}).fill('Sweets');
   await search.getByRole('button', {name: 'Search', exact: true}).click();
   await page.waitForURL('**/menu?q=Sweets');
   await page.getByText('Sweets sample', {exact:true}).first().waitFor();
   await page.goBack();
   await sweets.waitFor();
  }
  await sweets.click();
  await page.waitForURL('**/menu?category=7');
  assert.equal(await page.locator('.customer-bottom-navigation [data-nav-icon=home]').getAttribute('href'),'/');
  await page.reload();
  assert.equal(await page.evaluate(()=>JSON.parse(localStorage.getItem('gokul-selected-branch')).id),1);

  await page.goto(`${base}/branches`);
  await page.locator('.gokul-mobile-launch').waitFor({state:'hidden'});
  const browse=page.getByRole('button',{name:'Browse menu · Test branch 2',exact:true});
  const details=page.getByRole('link',{name:'Branch details · Test branch 2',exact:true});
  for(const action of [browse,details]) {
   await action.waitFor();
   assert.ok((await action.boundingBox()).height>=44,'branch actions have a 44px tap target');
   const ratio=await contrastFor(action);
   assert.ok(ratio>=4.5,`${await action.textContent()} contrast at ${width}px was ${ratio.toFixed(2)}:1`);
  }
  assert.ok(await page.getByRole('button',{name:'Test branch 4 · Currently not operational',exact:true}).isDisabled());
  assert.equal(await page.getByRole('link',{name:'Branch details · Test branch 4',exact:true}).getAttribute('href'),'/branches/4');
  await details.focus();
  await details.press('Enter');
  await page.waitForURL('**/branches/2');
  await page.getByRole('heading',{name:'Test branch 2',exact:true}).waitFor();
  await page.getByText('09:00–21:00 IST',{exact:true}).waitFor();
  assert.match(await page.getByRole('link',{name:/Get directions/}).getAttribute('href'),/Test%20pickup%20address/);
  assert.equal(await page.evaluate(()=>JSON.parse(localStorage.getItem('gokul-selected-branch')).id),1,'viewing details preserves the current ordering branch');
  await page.goto(`${base}/branches`);
  await page.locator('.gokul-mobile-launch').waitFor({state:'hidden'});
  await browse.click();
  await page.waitForURL('**/menu');
  assert.equal(await page.evaluate(()=>JSON.parse(localStorage.getItem('gokul-selected-branch')).id),2);

  await page.evaluate(()=>localStorage.removeItem('gokul-selected-branch'));
  await page.goto(`${base}/menu?category=7`);
  await page.locator('.gokul-mobile-launch').waitFor({state:'hidden'});
  const pickup=page.getByRole('heading',{name:'Select your pickup branch'}).locator('..');
  await pickup.getByRole('button',{name:/Select a branch/}).click();
  await pickup.getByRole('button',{name:/Test branch 2/}).click();
  await pickup.waitFor({state:'detached'});
  assert.equal(new URL(page.url()).search,'?category=7','in-place selection preserves the category deep link');
  for(const startWithBranch of [true,false]) {
   if(!startWithBranch)await page.evaluate(()=>localStorage.removeItem('gokul-selected-branch'));
   await page.goto(`${base}/menu?category=7`);
   await page.locator('.gokul-mobile-launch').waitFor({state:'hidden'});
   await page.locator('header .future-branch-control button[popovertarget]').click();
   await page.locator('[popover]:popover-open').getByRole('button',{name:/Test branch 1/}).click();
   await page.waitForFunction(()=>JSON.parse(localStorage.getItem('gokul-selected-branch'))?.id===1);
   await pickup.waitFor({state:'detached'});
   assert.equal(new URL(page.url()).search,'?category=7','header selection preserves the category deep link');
  }
  const categoryPicker=page.locator('.menu-floating-category-trigger');
  const categoryChoices=page.getByRole('navigation',{name:'Jump to menu category'});
  const selectCategory=async name=>{
   await categoryPicker.click();
   await categoryChoices.getByRole('button',{name:new RegExp(`^${name}\\b`)}).click();
  };
  const sweetsSection=page.locator('#menu-category-7');
  const thaliSection=page.locator('#menu-category-9');
  await sweetsSection.waitFor();
  const historyBeforeCategory=await page.evaluate(()=>history.length);
  await selectCategory('Thali');
  await thaliSection.waitFor();
  await sweetsSection.waitFor({state:'detached'});
  assert.equal(new URL(page.url()).searchParams.get('category'),'9');
  assert.equal(await page.evaluate(()=>history.length),historyBeforeCategory,'changing categories does not add history entries');
  await page.evaluate(()=>window.scrollTo({top:0,behavior:'instant'}));
  await headerPicker.click();
  await page.locator('[popover]:popover-open').getByRole('button',{name:/Test branch 2/}).click();
  await page.waitForFunction(()=>JSON.parse(localStorage.getItem('gokul-selected-branch'))?.id===2);
  await thaliSection.waitFor();
  await sweetsSection.waitFor({state:'detached'});
  assert.equal(new URL(page.url()).searchParams.get('category'),'9','switching branches preserves the latest category');
  const menuSearch=page.locator('#gokul-menu-search');
  const filters=page.getByRole('button',{name:'Browse all item categories'});
  const maximum=page.getByRole('spinbutton',{name:'Maximum price'});
  if(width<=640) {
   await filters.click();
   await maximum.fill('150');
   await page.getByRole('button',{name:'Show items',exact:true}).click();
  }
  await menuSearch.fill('Thali sample');
  await page.reload();
  await thaliSection.waitFor();
  await sweetsSection.waitFor({state:'detached'});
  assert.equal(await menuSearch.inputValue(),'Thali sample','refresh restores search within the current category');
  if(width<=640) {
   await filters.click();
   assert.equal(await maximum.inputValue(),'150','refresh restores the maximum price within the current category');
   await page.getByRole('button',{name:'Show items',exact:true}).click();
  }
  await page.goto(base);
  await home.getByRole('link',{name:'Thali',exact:true}).click();
  await page.waitForURL('**/menu?category=9');
  await thaliSection.waitFor();
  assert.equal(await menuSearch.inputValue(),'','a fresh category link starts with an empty search');
  if(width<=640) {
   await filters.click();
   assert.equal(await maximum.inputValue(),'','a fresh category link starts with no price filter');
   await page.getByRole('button',{name:'Show items',exact:true}).click();
  }
  await selectCategory('All items');
  await sweetsSection.waitFor();
  assert.equal(new URL(page.url()).searchParams.has('category'),false,'clearing the filter clears the category link');
  if(width<=640) {
   const sugarFreeSection=page.locator('#menu-category-27');
   await page.getByRole('button',{name:'Browse Sweets',exact:true}).click();
   await thaliSection.waitFor({state:'detached'});
   assert.equal(new URL(page.url()).searchParams.get('browse'),'Sweets');
   assert.equal(new URL(page.url()).searchParams.has('category'),false);
   await page.reload();
   await sweetsSection.waitFor();
   await sugarFreeSection.waitFor();
   await thaliSection.waitFor({state:'detached'});
   await page.evaluate(()=>window.scrollTo({top:0,behavior:'instant'}));
   await headerPicker.click();
   await page.locator('[popover]:popover-open').getByRole('button',{name:/Test branch 3/}).click();
   await page.locator('#menu-category-28').waitFor();
   await sugarFreeSection.waitFor({state:'detached'});
   assert.equal(await thaliSection.count(),0,'only the sweets family stays visible when its category IDs change');
   assert.equal(new URL(page.url()).searchParams.get('browse'),'Sweets');
  } else {
   await page.goto(`${base}/menu?browse=Sweets`);
   await sweetsSection.waitFor();
   await page.locator('#menu-category-27').waitFor();
   await thaliSection.waitFor({state:'detached'});
  }
  const openThaliFromHome=async()=>{
   await home.getByRole('link',{name:'Thali',exact:true}).click();
   await page.waitForURL('**/menu?category=9');
   await thaliSection.waitFor();
  };
  await page.goto(base);
  await openThaliFromHome();
  await menuSearch.fill('Thali sample');
  await page.evaluate(()=>window.scrollTo({top:0,behavior:'instant'}));
  await page.locator('header').getByRole('link',{name:'Gokul Sweets · Home'}).click();
  await page.waitForURL(base+'/');
  await openThaliFromHome();
  assert.equal(await menuSearch.inputValue(),'','a second visit to the same link starts clean');
  await menuSearch.fill('Thali');
  await page.goBack();
  await page.waitForURL(base+'/');
  await page.goBack();
  await page.waitForURL('**/menu?category=9');
  await thaliSection.waitFor();
  assert.equal(await menuSearch.inputValue(),'Thali sample','Back restores the search from the earlier visit');
  await page.goForward();
  await page.waitForURL(base+'/');
  await page.goForward();
  await page.waitForURL('**/menu?category=9');
  await thaliSection.waitFor();
  assert.equal(await menuSearch.inputValue(),'Thali','Forward restores the search from the later visit');

  await page.locator('.customer-bottom-navigation [data-nav-icon="menu"]').click();
  await page.waitForURL(`${base}/menu`);
  await selectCategory('Biscuits');
  const biscuitsSection=page.locator('#menu-category-19');
  await biscuitsSection.waitFor();
  await menuSearch.fill('Biscuits sample');
  await page.goBack();
  await page.waitForURL('**/menu?category=9');
  await thaliSection.waitFor();
  await biscuitsSection.waitFor({state:'detached'});
  assert.equal(await menuSearch.inputValue(),'Thali','Back restores the previous entry without remounting the menu');
  await page.goForward();
  await page.waitForURL('**/menu?category=19');
  await biscuitsSection.waitFor();
  await thaliSection.waitFor({state:'detached'});
  assert.equal(await menuSearch.inputValue(),'Biscuits sample','Forward restores the next entry without remounting the menu');
  assert.deepEqual(errors,[]);
  await context.close();
  console.log(`PASS: legacy entrance and direct ordering at ${width}px`);
 }
} finally {await browser.close();}
