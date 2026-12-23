"use client";
import {useLayoutEffect,useId,useRef,type ReactNode,type RefObject} from "react";
import {createPortal} from "react-dom";
import {useStorefrontFeatures} from "@/hooks/useStorefrontFeatures";
import styles from "./MenuDiscoverySheet.module.css";
import {useMenuSheetDismiss} from "@/hooks/useMenuSheetDismiss";
import {T,useTranslation} from "@/lib/language";

export default function MenuDiscoverySheet({title,children,onClose,onDismissStart,className,returnFocusId,restoreFocus,initialFocusSelector,initialScroll,restoreFocusOnClose,fitVisualViewport=false,stableMenuLayer=false,preservePageScroll=false,tactile=false,footer,closeLabel="Close",hideClose=false,immediateDismiss=false,inlineModal=false}:{title:string;children:ReactNode;onClose:()=>void;onDismissStart?:()=>void;className?:string;returnFocusId?:string;restoreFocus?:HTMLElement|null;initialFocusSelector?:string;initialScroll?:{x:number;y:number};restoreFocusOnClose?:RefObject<boolean>;fitVisualViewport?:boolean;stableMenuLayer?:boolean;preservePageScroll?:boolean;tactile?:boolean;footer?:ReactNode|((close:()=>void)=>ReactNode);closeLabel?:string;hideClose?:boolean;immediateDismiss?:boolean;inlineModal?:boolean}){
 const translate=useTranslation(),features=useStorefrontFeatures();
 const polished=tactile&&!!(features?.futuristicStorefrontV2||features?.checkoutExperienceV2);
 const dialog=useRef<HTMLDialogElement>(null),titleId=useId();
 const dismiss=useMenuSheetDismiss(dialog,onClose,tactile,onDismissStart,!immediateDismiss);
 const closeImmediately=()=>{onDismissStart?.();onClose();};
 useLayoutEffect(()=>{
  const surface=dialog.current,previous=restoreFocus??document.activeElement as HTMLElement|null;
  const body=document.body,root=document.documentElement,y=initialScroll?.y??window.scrollY,x=initialScroll?.x??window.scrollX;
  // Dish details use a normal, non-top-layer dialog. Avoid reparenting the
  // entire scrolling page or calling showModal/close on repeated mobile taps.
  if(inlineModal&&surface){
   const overlay=surface.parentElement;
   const savedRoot=root.style.overflow,savedBody=body.style.overflow,savedAnchor=root.style.overflowAnchor;
   const changed=new Set<HTMLElement>();
   const isolate=()=>{
    for(let node:HTMLElement|null=overlay;node&&node!==body;node=node.parentElement){
     for(const sibling of Array.from(node.parentElement?.children??[])){
      if(sibling!==node&&sibling instanceof HTMLElement&&!sibling.inert){sibling.inert=true;changed.add(sibling);}
     }
    }
   };
   isolate();
   const observer=new MutationObserver(isolate);
   for(let node:HTMLElement|null=overlay;node&&node!==body;node=node.parentElement){
    if(node.parentElement)observer.observe(node.parentElement,{childList:true});
   }
   root.style.overflow="hidden";body.style.overflow="hidden";root.style.overflowAnchor="none";
   surface.querySelector<HTMLElement>(initialFocusSelector??"[data-sheet-close]")?.focus({preventScroll:true});
   return()=>{
    observer.disconnect();
    changed.forEach(node=>{node.inert=false;});
    root.style.overflow=savedRoot;body.style.overflow=savedBody;root.style.overflowAnchor=savedAnchor;
    if(restoreFocusOnClose?.current!==false&&previous?.isConnected)previous.focus({preventScroll:true});
    // WebKit can scroll the document while focusing an element in a fixed overlay.
    // Restore the entry coordinates after releasing overflow and returning focus.
    if(window.scrollX!==x||window.scrollY!==y)window.scrollTo({left:x,top:y,behavior:"instant"});
    // WebKit may apply another focus scroll after React's layout cleanup.
    // Correct once after the overlay is removed, but never move a newly focused control.
    requestAnimationFrame(()=>{
     if(surface.isConnected||!previous?.isConnected||previous.inert||document.activeElement!==previous)return;
     if(window.scrollX!==x||window.scrollY!==y)window.scrollTo({left:x,top:y,behavior:"instant"});
    });
   };
  }
  const saved={position:body.style.position,top:body.style.top,left:body.style.left,width:body.style.width,overflow:body.style.overflow,rootOverflow:root.style.overflow};
  // Keep the scroll container and its compositor layers in place for the order reminder.
  // The modal's open state locks root scrolling in CSS without moving the page.
  if(!preservePageScroll){
   body.style.position="fixed";body.style.top=`-${y}px`;body.style.left=`-${x}px`;body.style.width="100%";body.style.overflow="hidden";root.style.overflow="hidden";
  }
  const viewport=fitVisualViewport?window.visualViewport:null;
  const fit=()=>{
   if(!viewport)return;
   surface?.style.setProperty("--menu-viewport-top",`${viewport.offsetTop}px`);
   surface?.style.setProperty("--menu-viewport-height",`${viewport.height}px`);
  };
  fit();
  viewport?.addEventListener("resize",fit);
  viewport?.addEventListener("scroll",fit);
  if(surface?.isConnected&&!surface.open)surface.showModal();
  if(initialFocusSelector)surface?.querySelector<HTMLElement>(initialFocusSelector)?.focus({preventScroll:true});
  return()=>{
   viewport?.removeEventListener("resize",fit);viewport?.removeEventListener("scroll",fit);
   surface?.close();
   if(!preservePageScroll){
    Object.assign(body.style,{position:saved.position,top:saved.top,left:saved.left,width:saved.width,overflow:saved.overflow});root.style.overflow=saved.rootOverflow;
    window.scrollTo({left:x,top:y,behavior:"instant"});
   }
   // This ref is an explicit close-time decision made by the caller.
   // eslint-disable-next-line react-hooks/exhaustive-deps
   if(restoreFocusOnClose?.current===false)return;
   const resolveTarget=()=>restoreFocus&&returnFocusId?document.getElementById(returnFocusId):previous?.isConnected?previous:returnFocusId?document.getElementById(returnFocusId):null;
   const target=resolveTarget();
   target?.focus({preventScroll:true});
   const focusAfterClose=document.activeElement;
   if(preservePageScroll)return;
   // A temporarily inert or removed trigger may need another frame. Preserve newer focus.
   let attempts=0;
   const restore=()=>{
    const current=resolveTarget(), focused=document.activeElement;
    if(!current?.isConnected||focused===current||(current===target&&focusAfterClose===target))return;
    if(focused&&focused!==focusAfterClose&&focused!==body&&focused!==root)return;
    current.focus({preventScroll:true});
    if(document.activeElement!==current&&attempts++<20)requestAnimationFrame(restore);
   };
   requestAnimationFrame(restore);
  };
 },[returnFocusId,restoreFocus,initialFocusSelector,initialScroll,restoreFocusOnClose,fitVisualViewport,preservePageScroll,inlineModal]);
 const content=<>
  <header><h2 id={titleId}><T text={title}/></h2>{!polished&&!hideClose&&<button type="button" aria-label={closeLabel==="Close"?undefined:translate(closeLabel)} onClick={()=>tactile?dismiss(true):closeImmediately()} data-sheet-close autoFocus={!inlineModal&&!initialFocusSelector}><T text="Close"/> ×</button>}</header>
  <div tabIndex={polished?0:undefined} className={`mobile-menu-suggestion-body ${polished?styles.scrollBody:""}`}>{children}</div>
  {footer&&<footer className={styles.footer}>{typeof footer==="function"?footer(()=>tactile?dismiss():closeImmediately()):footer}</footer>}
 </>;
 const sheet=<dialog ref={dialog} open={inlineModal||undefined} aria-modal={inlineModal||undefined} data-inline-modal={inlineModal||undefined} data-preserve-page-scroll={preservePageScroll||undefined} className={`mobile-menu-suggestion-dialog ${styles.dialog} ${tactile?styles.motion:""} ${polished?styles.polished:""} ${className??""}`} aria-labelledby={titleId} onKeyDown={event=>{
  if(!inlineModal)return;
  if(event.key==="Escape"){event.preventDefault();event.stopPropagation();dismiss();return;}
  if(event.key!=="Tab")return;
  const controls=Array.from(event.currentTarget.querySelectorAll<HTMLElement>('button:not(:disabled),a[href],input:not(:disabled),select:not(:disabled),textarea:not(:disabled),[tabindex]:not([tabindex="-1"])')).filter(node=>node.getClientRects().length>0);
  const first=controls[0],last=controls.at(-1);
  if(event.shiftKey&&document.activeElement===first){event.preventDefault();last?.focus({preventScroll:true});}
  else if(!event.shiftKey&&document.activeElement===last){event.preventDefault();first?.focus({preventScroll:true});}
 }} onCancel={event=>{event.preventDefault();if(tactile)dismiss();else closeImmediately();}} onClick={event=>{if(inlineModal)return;const box=event.currentTarget.getBoundingClientRect();if(event.target===event.currentTarget&&(event.clientX<box.left||event.clientX>box.right||event.clientY<box.top||event.clientY>box.bottom)){if(tactile)dismiss();else closeImmediately();}}}>
  {polished&&!hideClose&&<button type="button" className={styles.floatingClose} aria-label={translate(closeLabel)} onClick={()=>dismiss(true)} data-sheet-close autoFocus={!inlineModal}><span aria-hidden="true">×</span></button>}
  {polished?<div className={styles.frame}>{content}</div>:content}
 </dialog>;
 // A native modal leaves the top layer if a keyed card moves its DOM subtree.
 // Keep menu-owned dialogs under the same themed shell but outside sortable rows.
 const host=stableMenuLayer&&typeof document!=="undefined"
  ?document.querySelector<HTMLElement>('.app-container[data-customer-route="/menu"]')
  :null;
 const layer=inlineModal?<div className={styles.inlineOverlay} onClick={event=>{if(event.target===event.currentTarget)dismiss();}}>{sheet}</div>:sheet;
 return host?createPortal(layer,host):layer;
}
