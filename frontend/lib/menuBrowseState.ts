export type MenuBrowseState={savedAt:number;search:string;categoryId:number|null;categories:number[]|null;maximum:number|null;portions:boolean;browseId:number|null;scrollY:number};
const prefix="gokul-menu-browse-v1:";
const entryStorageKey="gokul-menu-history-v1";
const maxEntries=50;
function validMenuBrowse(value:MenuBrowseState|null,now:number):MenuBrowseState|null {
 if(!value||!Number.isFinite(value.savedAt)||now-value.savedAt<0||now-value.savedAt>1800000||typeof value.search!=="string"||value.search.length>200)return null;
 const id=(n:unknown)=>n===null||Number.isInteger(n)&&Number(n)>0;
 if(!id(value.categoryId)||!id(value.browseId)||value.categories!==null&&(!Array.isArray(value.categories)||value.categories.length>500||!value.categories.every(n=>Number.isInteger(n)&&n>0))||value.maximum!==null&&(!Number.isFinite(value.maximum)||value.maximum<0)||typeof value.portions!=="boolean"||!Number.isFinite(value.scrollY)||value.scrollY<0)return null;
 return value;
}
export function readMenuBrowse(storage:Pick<Storage,"getItem">|null,branchId:number,now=Date.now()):MenuBrowseState|null{
 try{return validMenuBrowse(JSON.parse(storage?.getItem(prefix+branchId)??"null"),now);}
 catch{return null;}
}
export function writeMenuBrowse(storage:Pick<Storage,"setItem">|null,branchId:number,value:MenuBrowseState){try{storage?.setItem(prefix+branchId,JSON.stringify(value));}catch{/* Browsing remains usable with storage blocked/full. */}}

function readMenuEntries(storage:Pick<Storage,"getItem">):Record<string,MenuBrowseState> {
 try{
  const entries=JSON.parse(storage.getItem(entryStorageKey)??"{}");
  return entries&&typeof entries==="object"&&!Array.isArray(entries)?entries:{};
 }catch{return {};}
}

export function readMenuBrowseEntry(storage:Pick<Storage,"getItem">|null,branchId:number,entryId:string,now=Date.now()):MenuBrowseState|null {
 try{return storage?validMenuBrowse(readMenuEntries(storage)[`${entryId}:${branchId}`]??null,now):null;}
 catch{return null;}
}

export function writeMenuBrowseEntry(storage:Pick<Storage,"getItem"|"setItem">|null,branchId:number,entryId:string,value:MenuBrowseState) {
 if(!storage)return;
 try{
  const entries=readMenuEntries(storage);
  const key=`${entryId}:${branchId}`;
  const recent=Object.entries(entries)
   .filter(([id,state])=>id!==key&&validMenuBrowse(state,value.savedAt))
   .sort((a,b)=>b[1].savedAt-a[1].savedAt)
   .slice(0,maxEntries-1);
  storage.setItem(entryStorageKey,JSON.stringify(Object.fromEntries([[key,value],...recent])));
 } catch{/* Browsing remains usable with storage blocked/full. */}
}

export function browserMenuStorage():Storage|null{try{return window.sessionStorage;}catch{return null;}}
