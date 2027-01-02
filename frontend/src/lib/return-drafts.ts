import type { Address } from "./commerce-types.ts";

// Compare delivery details across a single visit without retaining address text.
async function deliveryKey(address: Address) {
  if (!globalThis.crypto?.subtle) return null;
  const fields = [address.recipientName, address.recipientPhone, address.postalCode, address.addressLine1, address.addressLine2];
  const data = new TextEncoder().encode(JSON.stringify(fields));
  const digest = await crypto.subtle.digest("SHA-256", data);
  return new Uint8Array(digest).join(",");
}

type AddressDraft = { memberId: number; version: number; id: number; key: Promise<string | null> };
type CouponDraft = { memberId: number; version: number; id: number };
type ComparisonDraft = {
  query: string;
  ids: number[];
  names: Record<number, string>;
  thumbnails: Record<number, string | null>;
  scrollY: number;
  detailId?: number;
};

type CartDraft = {
  memberId: number;
  version: number;
  detailId: number;
  quantities: Record<number, string>;
};

// One round trip, scoped to the mounted shell.
export function createReturnDrafts() {
  let cart: CartDraft | null = null;
  let delivery: AddressDraft | null = null;
  let coupon: CouponDraft | null = null;
  let comparison: ComparisonDraft | null = null;
  return {
    visit(path: string, memberId: number | null) {
      if (cart && (cart.memberId !== memberId || (path !== "/cart" && path !== `/products/${cart.detailId}`))) cart = null;
      const inCheckout = path === "/checkout" || path === "/addresses";
      if (!inCheckout || coupon?.memberId !== memberId) coupon = null;
      if (!inCheckout || delivery?.memberId !== memberId) delivery = null;
      if (comparison && path !== "/products") {
        const destination = comparison.detailId === undefined ? "/compare" : `/products/${comparison.detailId}`;
        if (path !== destination) comparison = null;
      }
    },
    saveCart(value: CartDraft) { cart = value; },
    takeCart(memberId: number | null, version: number) {
      const saved = cart;
      cart = null;
      if (!saved || saved.memberId !== memberId) return null;
      if (saved.version !== version) return { quantities: null, notice: "장바구니가 변경되어 이전 입력 대신 최신 수량을 표시합니다." };
      return { quantities: saved.quantities, notice: null };
    },
    saveAddress(memberId: number, version: number, address: Address) {
      delivery = { memberId, version, id: address.addressId, key: deliveryKey(address).catch(() => null) };
    },
    async takeAddress(memberId: number | null, version: number, addresses: Address[]) {
      const saved = delivery;
      delivery = null;
      if (!saved || saved.memberId !== memberId) return null;
      const current = addresses.find(item => item.addressId === saved.id);
      if (!current) return { id: null, notice: "선택한 배송지가 없어졌어요. 배송지를 다시 선택해 주세요." };
      if (saved.version !== version) return { id: null, notice: "장바구니가 변경됐어요. 배송지를 다시 선택해 주세요." };
      const key = await saved.key;
      const currentKey = await deliveryKey(current).catch(() => null);
      if (!key || !currentKey) return { id: null, notice: "수령 정보를 확인하고 배송지를 다시 선택해 주세요." };
      if (key !== currentKey) {
        return { id: null, notice: "수령 정보가 변경됐어요. 배송지를 다시 선택해 주세요." };
      }
      return { id: current.addressId, notice: null };
    },
    saveCoupon(value: CouponDraft | null) { coupon = value; },
    takeCoupon(memberId: number | null, version: number, available: number[]) {
      const saved = coupon;
      coupon = null;
      if (!saved || saved.memberId !== memberId) return null;
      if (saved.version !== version) return { id: null, notice: "장바구니가 변경되어 쿠폰 선택을 해제했어요." };
      if (!available.includes(saved.id)) return { id: null, notice: "이전에 선택한 쿠폰을 사용할 수 없어 선택을 해제했어요." };
      return { id: saved.id, notice: null };
    },
    saveComparison(value: ComparisonDraft) { comparison = value; },
    takeComparison(query: string) {
      const saved = comparison;
      comparison = null;
      return saved?.query === query ? saved : null;
    },
  };
}
