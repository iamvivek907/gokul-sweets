import {parseAndroidRelease,parseGithubAndroidReleases,GOKUL_ANDROID_RELEASE_API,type AndroidRelease} from "@/lib/mobileRelease";

/** DEV packages are deliberately not advertised on the production storefront. */
export function isDevAppDistribution():boolean{
 return process.env.NEXT_PUBLIC_API_URL==="https://api-dev.gokulsweets.in";
}

/** Shared, public release catalogue; versioned APKs are independent of frontend deployment. */
export async function latestAndroid():Promise<AndroidRelease|null>{
 if(!isDevAppDistribution())return null;
 const raw=process.env.GOKUL_ANDROID_RELEASE_MANIFEST_URL;
 try{
  if(raw){
   const url=new URL(raw);if(url.protocol!=="https:"||url.username||url.password)return null;
   const result=await fetch(url,{next:{revalidate:300},redirect:"error",signal:AbortSignal.timeout(5000)});
   return result.ok?parseAndroidRelease(await result.json(),raw):null;
  }
  const result=await fetch(GOKUL_ANDROID_RELEASE_API,{next:{revalidate:300},redirect:"error",signal:AbortSignal.timeout(5000),headers:{Accept:"application/vnd.github+json"}});
  return result.ok?parseGithubAndroidReleases(await result.json()):null;
 }catch{return null;}
}
