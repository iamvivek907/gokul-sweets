import type {Metadata} from "next";
import Link from "next/link";
import {testFlightLink,appStoreLink} from "@/lib/mobileRelease";
import {isDevAppDistribution,latestAndroid} from "@/lib/androidReleaseCatalogue";

// Refresh the public release catalogue independently of frontend deployments.
export const revalidate=300;
export const metadata:Metadata={title:"Gokul app installation centre",robots:{index:false,follow:false}};

export default async function AppDownloads(){
 const dev=isDevAppDistribution();
 const android=await latestAndroid();
 const apps=[{role:"staff" as const,title:"Gokul Staff",description:"Accept orders, monitor the branch queue and receive operational alerts.",store:appStoreLink(process.env.GOKUL_STAFF_APP_STORE_URL),test:testFlightLink(process.env.GOKUL_STAFF_TESTFLIGHT_URL),icon:"S"},{role:"rider" as const,title:"Gokul Rider",description:"Manage your shift, receive trip offers and confirm customer deliveries.",store:appStoreLink(process.env.GOKUL_RIDER_APP_STORE_URL),test:testFlightLink(process.env.GOKUL_RIDER_TESTFLIGHT_URL),icon:"R"}];
 return <main className="mx-auto max-w-5xl px-4 py-8 sm:px-8 sm:py-12 text-[#28201d]">
  <Link href="/" className="inline-flex min-h-11 items-center text-sm font-semibold text-[#7a1625]">← Gokul Sweets</Link>
  <div className="rounded-3xl bg-[#7a1625] px-6 py-8 text-white sm:p-10">
   <span className="rounded-full bg-white px-3 py-1 text-xs font-bold text-[#7a1625]">TEAM APPS · {dev?"DEV / TESTING":"INSTALLATION"}</span>
   <h1 className="mt-4 text-3xl font-bold sm:text-4xl">Your app installation centre</h1>
   <p className="mt-2 max-w-xl text-base text-[#fff6ec]">Install or update the approved Staff and Rider apps. Your branch supervisor approves device access separately.</p>
  </div>
  <div className="mt-6 grid gap-4 md:grid-cols-2">{apps.map(app=><article key={app.role} className="rounded-2xl border border-[#e6dace] bg-white p-5 shadow-sm sm:p-6">
   <div className="flex gap-4"><div aria-hidden="true" className="grid h-14 w-14 shrink-0 place-items-center rounded-2xl bg-[#7a1625] text-2xl font-bold text-white">{app.icon}</div><div><h2 className="text-xl font-bold">{app.title}</h2><p className="mt-1 text-sm leading-relaxed text-stone-700">{app.description}</p></div></div>
   <div className="mt-5 rounded-xl border border-stone-200 p-4"><h3 className="font-bold">Android</h3>{android?<><p className="mt-1 text-sm text-stone-700">Version {android.version} · Build {android.build} · {(android.apps[app.role].bytes/1048576).toFixed(1)} MB</p><a className="mt-3 flex min-h-12 items-center justify-center rounded-xl bg-[#7a1625] px-3 text-center font-semibold text-white" href={android.apps[app.role].url}>Download signed APK</a><details className="mt-3 text-xs text-stone-700"><summary>Release information</summary><p className="mt-2 break-all">SHA-256: {android.apps[app.role].sha256}</p><p>Published: {new Date(android.publishedAt).toLocaleDateString("en-IN",{timeZone:"Asia/Kolkata"})}</p></details></>:<p role="status" className="mt-2 rounded-lg bg-stone-100 p-3 text-sm text-stone-700">{dev?"No verified Android release is currently available. Check again shortly.":"Production Android distribution is not published yet."}</p>}</div>
   <div className="mt-3 rounded-xl border border-stone-200 p-4"><h3 className="font-bold">iPhone / iOS</h3><p className="mt-1 text-sm text-stone-700">Install and update securely through Apple.</p>{(!dev&&app.store)?<a href={app.store} className="mt-3 flex min-h-12 items-center justify-center rounded-xl border-2 border-[#7a1625] font-semibold text-[#7a1625]">View on the App Store</a>:dev&&app.test?<a href={app.test} className="mt-3 flex min-h-12 items-center justify-center rounded-xl border-2 border-[#7a1625] font-semibold text-[#7a1625]">Open TestFlight</a>:<p role="status" className="mt-2 rounded-lg bg-stone-100 p-3 text-sm text-stone-700">{dev?"TestFlight invitation not yet configured.":"App Store listing not yet configured."}</p>}</div>
  </article>)}</div>
  <section className="mt-6 rounded-2xl border border-[#e6dace] bg-[#fffaf3] p-5"><h2 className="text-lg font-bold">Update without losing your access</h2><ol className="mt-3 list-decimal space-y-2 pl-5 text-sm leading-relaxed text-stone-700"><li>Finish or pause active operational work before updating.</li><li>Android: install the newer APK over the existing app. Allow installation from this source only when prompted, then disable the permission again. Do not uninstall your app for routine updates.</li><li>iPhone: install or update {dev?"through TestFlight":"through the App Store"} when a new build is available.</li><li>Reopen the app and verify your device approval, notification health and shift before starting work.</li></ol></section>
  {!dev&&<p className="mt-4 text-sm"><a className="font-semibold underline text-[#7a1625]" href="https://dev.gokulsweets.in/downloads/apps">Looking for approved DEV testing apps?</a> DEV apps use the separate test environment.</p>}
  <p className="mt-5 text-sm leading-relaxed text-stone-700">Do not share staff or rider credentials. Installation alone does not grant access to orders or customer data.</p>
 </main>;
}
