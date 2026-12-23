import type {CartState} from "@/types/cart";
import type {MenuProduct} from "@/types/menu";

/** Produce the exact cart that will be verified and committed. Never mutate the live cart. */
export function prospectiveDeliveryCart(cart: CartState, branchId: number, product: MenuProduct,
                                         requestedWeight?: number, increment = false): CartState | undefined {
    if (cart.meals?.length) return undefined;
    if (increment && cart.branchId !== branchId) return undefined;
    const items = cart.branchId === branchId ? cart.items : [];
    const old = items.find(item=>item.product.id===product.id);
    if (increment && !old) return undefined;
    if (old && old.product.saleMode !== product.saleMode) return undefined;
    const minimum = product.minimumWeightGrams ?? 250;
    const weight = product.saleMode === "WEIGHT"
        ? increment ? (old?.weightGrams ?? minimum) + (product.weightStepGrams ?? 50) : requestedWeight
        : null;
    if (product.saleMode === "WEIGHT" && (weight == null || weight < minimum)) return undefined;
    const line = {product, quantity:product.saleMode === "WEIGHT" ? 1 : (old?.quantity ?? 0)+1, weightGrams:weight ?? null};
    return {...cart, branchId, items:old ? items.map(item=>item.product.id===product.id?line:item) : [...items,line]};
}
