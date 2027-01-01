export interface AdminBranch {

    id: number;

    code: string;

    name: string;

    address: string | null;

    city: string | null;

    state: string | null;

    pincode: string | null;

    phone: string | null;
    fssaiLicenceNumber: string | null;

    latitude: number | null;

    longitude: number | null;

    openingTime: string | null;

    closingTime: string | null;

    active: boolean;

    createdAt: string;

    updatedAt: string;
}


export interface AdminBranchCreateRequest {

    code: string;

    name: string;

    address: string | null;

    city: string | null;

    state: string | null;

    pincode: string | null;

    phone: string | null;
    fssaiLicenceNumber: string | null;

    latitude: number | null;

    longitude: number | null;

    openingTime: string | null;

    closingTime: string | null;

    active: boolean;
}


export interface AdminBranchUpdateRequest {

    name: string;

    address: string | null;

    city: string | null;

    state: string | null;

    pincode: string | null;

    phone: string | null;
    fssaiLicenceNumber: string | null;

    latitude: number | null;

    longitude: number | null;

    openingTime: string | null;

    closingTime: string | null;

    expectedUpdatedAt: string | null;

    locationConfirmed: boolean;
}
