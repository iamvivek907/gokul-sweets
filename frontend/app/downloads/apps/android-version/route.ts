import {latestAndroid,isDevAppDistribution} from "@/lib/androidReleaseCatalogue";

/** No credentials, no user state, no unpublished build numbers. Native clients only compare a release that exists. */
export const revalidate=300;

export async function GET(){
 if(!isDevAppDistribution())return Response.json({available:false},{status:404});
 const release=await latestAndroid();
 if(!release)return Response.json({available:false},{headers:{"Cache-Control":"public, max-age=60"}});
 return Response.json({available:true,build:release.build,version:release.version},{headers:{"Cache-Control":"public, max-age=60"}});
}
