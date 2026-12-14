/** Public release manifests are metadata only. Never trust remote URLs outside the configured HTTPS release host. */
export type AndroidRelease={build:number;version:string;publishedAt:string;commit:string;apps:Record<"staff"|"rider",{url:string;sha256:string;bytes:number}>};
export function parseAndroidRelease(value:unknown,manifestUrl:string):AndroidRelease|null{
 try{
  const m=value as AndroidRelease,origin=new URL(manifestUrl);
  if(origin.protocol!=="https:"||!Number.isSafeInteger(m.build)||m.build<1||typeof m.version!=="string"||!/^[0-9A-Za-z.-]{1,32}$/.test(m.version)||!Number.isFinite(Date.parse(m.publishedAt))||!/^[a-f0-9]{40}$/.test(m.commit))return null;
  for(const role of ["staff","rider"] as const){
   const app=m.apps[role],url=new URL(app.url);if(url.origin!==origin.origin||url.username||url.password||url.search||url.hash||!url.pathname.endsWith(`/app-${role}-dev.apk`)||!url.pathname.includes(`/${m.build}-${m.commit}/`)||!/[a-f0-9]{64}/.test(app.sha256)||app.sha256.length!==64||!Number.isSafeInteger(app.bytes)||app.bytes<=0)return null;
  }
  return m;
 }catch{return null;}
}
export function testFlightLink(raw:string|undefined):string|null{
 try{const u=new URL(raw??"");return u.origin==="https://testflight.apple.com"&&!u.username&&!u.password&&!u.search&&!u.hash&&/^\/join\/[a-zA-Z0-9]+$/.test(u.pathname)?u.href:null;}catch{return null;}
}

/** Permanent unlisted or public App Store link for completed iOS releases. */
export function appStoreLink(raw:string|undefined):string|null{
 try{
  const u=new URL(raw??"");
  return u.origin==="https://apps.apple.com"&&!u.username&&!u.password&&!u.search&&!u.hash&&/^\/(?:[a-z]{2}\/)?app\/(?:[a-zA-Z0-9%._~-]+\/)?id[1-9][0-9]+\/?$/.test(u.pathname)?u.href:null;
 }catch{return null;}
}

const githubRepo="iamvivek907/gokul-sweets";
export const GOKUL_ANDROID_RELEASE_API=`https://api.github.com/repos/${githubRepo}/releases?per_page=100`;

/** Accept only published, complete Gokul DEV releases with verified asset digests.
 * Untrusted release text and URLs are never inserted directly into the download page.
 */
export function parseGithubAndroidReleases(value:unknown):AndroidRelease|null{
 if(!Array.isArray(value))return null;
 let latest:AndroidRelease|null=null;
 for(const release of value){
  try{
   if(release.draft!==false||release.prerelease!==true||typeof release.tag_name!=="string"||typeof release.body!=="string"||!Array.isArray(release.assets))continue;
   const tag=/^gokul-android-dev-([1-9][0-9]*)-([a-f0-9]{40})$/.exec(release.tag_name);
   if(!tag)continue;
   const m=JSON.parse(release.body),build=Number(tag[1]);
   if(!Number.isSafeInteger(build)||build>2100000000||m.build!==build||m.commit!==tag[2]||!/^([a-f0-9]{64})$/.test(m.signerSha256??"")||typeof m.version!=="string"||!/^[0-9A-Za-z.-]{1,32}$/.test(m.version)||!Number.isFinite(Date.parse(release.published_at)))continue;
   const apps={} as AndroidRelease["apps"];
   for(const role of ["staff","rider"] as const){
    const name=`app-${role}-dev.apk`,expected=m.apps[role];
    const assets=release.assets.filter((a:{name?:string})=>a.name===name);
    if(assets.length!==1)throw Error("Missing APK");
    const asset=assets[0],url=`https://github.com/${githubRepo}/releases/download/${release.tag_name}/${name}`;
    if(asset.state!=="uploaded"||asset.browser_download_url!==url||!Number.isSafeInteger(expected.bytes)||expected.bytes<=0||asset.size!==expected.bytes||typeof expected.sha256!=="string"||!/^[a-f0-9]{64}$/.test(expected.sha256)||asset.digest!=="sha256:"+expected.sha256)throw Error("Invalid APK");
    apps[role]={url,bytes:expected.bytes,sha256:expected.sha256};
   }
   if(!latest||build>latest.build) latest={build,commit:tag[2],version:m.version,publishedAt:release.published_at,apps};
  }catch{/* Incomplete or unrelated releases are never offered. */}
 }
 return latest;
}
