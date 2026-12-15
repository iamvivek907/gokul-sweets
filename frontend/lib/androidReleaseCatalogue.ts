import {unstable_cache} from "next/cache";
import {parseAndroidRelease,parseGithubAndroidReleases,GOKUL_ANDROID_RELEASE_API,type AndroidRelease} from "@/lib/mobileRelease";

/** DEV packages are deliberately not advertised on the production storefront. */
export function isDevAppDistribution():boolean{
 return process.env.NEXT_PUBLIC_API_URL==="https://api-dev.gokulsweets.in";
}

/** Cache validated snapshots, not raw HTTP responses. Failed refreshes must throw so Next's
 * Data Cache retains the last successful snapshot (including during ISR regeneration).
 * An authoritative withdrawal is a successful null, not a transient error.
 */
const verifiedRelease=unstable_cache(async(source:string,mirror:boolean):Promise<AndroidRelease|null>=>{
 const result=await fetch(source,{cache:"no-store",redirect:"error",signal:AbortSignal.timeout(5000),...(mirror?{}:{headers:{Accept:"application/vnd.github+json"}})});
 if(result.status===404||result.status===410)return null;
 if(!result.ok)throw new Error("Android release catalogue temporarily unavailable");
 const value:unknown=await result.json();
 if(mirror){
  const release=parseAndroidRelease(value,source);
  if(!release)throw new Error("Invalid Android release manifest");
  return release;
 }
 if(!Array.isArray(value)||value.some(r=>!r||typeof r.tag_name!=="string"||typeof r.draft!=="boolean"||typeof r.prerelease!=="boolean"||!Array.isArray(r.assets)))throw new Error("Invalid GitHub release catalogue");
 // A well-formed empty list or a withdrawn/incomplete build must not advertise revoked APKs.
 return parseGithubAndroidReleases(value);
},["gokul-android-dev-verified-release-v1"],{revalidate:300});

/** Shared public catalogue; each HTTPS source has its own cache key. */
export async function latestAndroid():Promise<AndroidRelease|null>{
 if(!isDevAppDistribution())return null;
 const raw=process.env.GOKUL_ANDROID_RELEASE_MANIFEST_URL;
 try{
  if(raw){
   const url=new URL(raw);
   if(url.protocol!=="https:"||url.username||url.password||url.search||url.hash)return null;
   return await verifiedRelease(url.href,true);
  }
  return await verifiedRelease(GOKUL_ANDROID_RELEASE_API,false);
 }catch{
  // Cold cache or invalid configuration: do not advertise an unverified build.
  return null;
 }
}
