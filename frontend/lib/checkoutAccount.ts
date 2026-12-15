import {apiClient,ApiError} from "@/services/apiClient";

/** The backend returns an opaque pseudonymous account namespace, never a typed phone number. */
export async function checkoutAccountScope():Promise<string|undefined>{
 try{
  const result=await apiClient<{authenticated:boolean;checkoutScope?:string}>("/api/customer/identity/me",{credentials:"include",signal:AbortSignal.timeout(5000)});
  return verifiedCheckoutScope(result);
 }catch(error){if(error instanceof ApiError&&[401,404].includes(error.status))return undefined;throw error;}
}
export function verifiedCheckoutScope(result:{authenticated:boolean;checkoutScope?:string}):string|undefined{
 return result.authenticated&&/^[0-9a-f]{64}$/.test(result.checkoutScope??"")?result.checkoutScope:undefined;
}
export function checkoutIdentityGeneration():string{return localStorage.getItem("gokul-customer-identity-revision")??"";}
