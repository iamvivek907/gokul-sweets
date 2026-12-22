"use client";
import {useEffect,useId,useRef,useState,type CSSProperties} from "react";
import {useStorefrontFeatures} from "@/hooks/useStorefrontFeatures";
import type {MenuCategory} from "@/types/menu";
import {T} from "@/lib/language";
import MenuDiscoverySheet from "./MenuDiscoverySheet";

export default function FloatingMenuCategories({categories,selectedId,allSelected=selectedId==null,hasCart,onSelect}:{categories:MenuCategory[];selectedId?:number;allSelected?:boolean;hasCart:boolean;onSelect:(id:number|null)=>void}) {
    const features=useStorefrontFeatures(),modern=!!(features?.futuristicStorefrontV2||features?.checkoutExperienceV2),panelId=useId(),triggerId=`${panelId}-trigger`;
    const [opener,setOpener]=useState<HTMLButtonElement|null>(null),[cartHeight,setCartHeight]=useState(0),[bottom,setBottom]=useState(68);
    const open=opener!==null;
    const triggerRef=useRef<HTMLButtonElement>(null);
    const [triggerSize,setTriggerSize]=useState({width:136,height:48});
    useEffect(()=>{
        let dock: HTMLElement | null = null, navigation: HTMLElement | null = null;
        let frame = 0;
        const update=()=>{
            frame=0;
            const nextDock=hasCart?document.querySelector<HTMLElement>(".gokul-floating-cart"):null;
            const nextNavigation=document.querySelector<HTMLElement>(".customer-bottom-navigation");
            if (dock!==nextDock) {if(dock)observer.unobserve(dock);dock=nextDock;if(dock)observer.observe(dock);}
            if (navigation!==nextNavigation) {if(navigation)observer.unobserve(navigation);navigation=nextNavigation;if(navigation)observer.observe(navigation);}
            const rect=triggerRef.current?.getBoundingClientRect();
            if(rect)setTriggerSize(previous=>{const width=Math.ceil(rect.width),height=Math.ceil(rect.height);return previous.width===width&&previous.height===height?previous:{width,height};});
            setCartHeight(dock?Math.ceil(dock.getBoundingClientRect().height):0);
            setBottom(Math.ceil(Math.max(dock?innerHeight-dock.getBoundingClientRect().top+12:0,(navigation?.offsetHeight??56)+12)));
        };
        const schedule=()=>{if(!frame)frame=requestAnimationFrame(update);};
        const observer=new ResizeObserver(schedule);
        if(triggerRef.current)observer.observe(triggerRef.current);
        const mutations=new MutationObserver(schedule);mutations.observe(document.body,{childList:true,subtree:true,attributes:true,attributeFilter:["style"]});
        window.addEventListener("resize",schedule);
        window.visualViewport?.addEventListener("resize",schedule);
        schedule();
        return()=>{cancelAnimationFrame(frame);mutations.disconnect();observer.disconnect();window.removeEventListener("resize",schedule);window.visualViewport?.removeEventListener("resize",schedule);};
    },[hasCart]);
    function select(id:number|null){setOpener(null);onSelect(id);}
    return <div className="menu-floating-categories" style={{"--category-trigger-width":`${triggerSize.width}px`,"--category-trigger-height":`${triggerSize.height}px`,"--floating-cart-height":`${cartHeight}px`,"--floating-menu-bottom":`${bottom}px`} as CSSProperties}>
        <button ref={triggerRef} id={triggerId} type="button" className="menu-floating-category-trigger" aria-haspopup="dialog" aria-expanded={open} aria-controls={panelId} style={open&&modern?{visibility:"hidden"}:undefined} onClick={event=>setOpener(event.currentTarget)}>
            <svg aria-hidden="true" viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" strokeWidth="1.8"><rect x="3" y="3" width="7" height="7" rx="2"/><rect x="14" y="3" width="7" height="7" rx="2"/><rect x="3" y="14" width="7" height="7" rx="2"/><rect x="14" y="14" width="7" height="7" rx="2"/></svg>
            <T text="Categories" />
        </button>
        {open&&<MenuDiscoverySheet title="Jump to a category" returnFocusId={triggerId} restoreFocus={opener} hideClose={modern} footer={modern?(close=><button className="menu-category-close" type="button" onClick={close}><T text="Close"/></button>):undefined} onClose={()=>setOpener(null)} className={`menu-floating-category-sheet ${modern?"menu-category-anchored":""}`}>

            <nav id={panelId} aria-label="Jump to menu category">
                <button type="button" aria-current={allSelected?"true":undefined} onClick={()=>select(null)}><T text="All items" /><span>{categories.reduce((total,category)=>total+category.products.length,0)}</span></button>
                {categories.map(category=><button type="button" key={category.id} aria-current={selectedId===category.id?"true":undefined} onClick={()=>select(category.id)}>
                    <span>{category.name}</span><span>{category.products.length}</span>
                </button>)}
            </nav>
        </MenuDiscoverySheet>}
    </div>;
}
