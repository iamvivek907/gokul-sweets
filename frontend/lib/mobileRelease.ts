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
