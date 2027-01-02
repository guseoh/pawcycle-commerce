"use client";

import { useReturnDrafts } from "@/components/customer-shell";
import Link from "next/link";
import { useCallback, useEffect, useRef, useState } from "react";
import { AuthRequiredState, ErrorState, LoadingState } from "@/components/async-state";
import { ApiError, withRequestReference } from "@/lib/api";
import { useAuth } from "@/lib/auth-context";
import { buildLoginHref, formatPrice, notifyCommerceChanged } from "@/lib/frontend-utils";
import { addressApi, type Address } from "@/lib/address-api";
import { cartApi, type CartItem, type PricingBreakdown } from "@/lib/cart-api";
import { checkoutApi, type CheckoutResult } from "@/lib/checkout-api";
import { couponApi, type MemberCoupon } from "@/lib/coupon-api";
import { newIdempotencyKey } from "@/lib/subscription-api";
import { TossPaymentWidget } from "@/components/toss-payment-widget";

function PriceSummary({ pricing, couponSelected }: { pricing: PricingBreakdown; couponSelected: boolean }) {
  return <dl className="price-summary"><div><dt>상품 금액</dt><dd>{formatPrice(pricing.originalAmount)}</dd></div><div><dt>할인</dt><dd>{couponSelected && pricing.discountAmount === 0 ? "주문 시 확정" : pricing.discountAmount ? `-${formatPrice(pricing.discountAmount)}` : formatPrice(0)}</dd></div><div><dt>배송비</dt><dd>{pricing.shippingFee ? formatPrice(pricing.shippingFee) : "무료"}</dd></div><div className="price-summary-total"><dt>{couponSelected ? "예상 결제 금액" : "주문 금액"}</dt><dd>{formatPrice(pricing.paymentAmount)}</dd></div></dl>;
}

export default function CheckoutPage() {
  const auth = useAuth();
  const drafts = useReturnDrafts();
  const [couponNotice, setCouponNotice] = useState<string | null>(null);
  const [cart, setCart] = useState<CartItem[] | null>(null);
  const [cartVersion, setCartVersion] = useState<number | null>(null);
  const [pricing, setPricing] = useState<PricingBreakdown | null>(null);
  const [addresses, setAddresses] = useState<Address[] | null>(null);
  const [coupons, setCoupons] = useState<MemberCoupon[] | null>(null);
  const [couponError, setCouponError] = useState<string | null>(null);
  const [addressNotice, setAddressNotice] = useState<string | null>(null);
  const [addressId, setAddressId] = useState<number | null>(null);
  const [couponId, setCouponId] = useState<number | null>(null);
  const [result, setResult] = useState<CheckoutResult | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [retry, setRetry] = useState(0);
  const [busy, setBusy] = useState(false);
  const key = useRef<string | null>(null);
  const keyIdentity = useRef<string | null>(null);

  const load = useCallback(async (): Promise<boolean> => {
    if (auth.status !== "authenticated") return false;
    setCoupons(null);
    try {
      const [cartResult, addressResult] = await Promise.all([cartApi.get(), addressApi.list()]);
      const delivery = await drafts.takeAddress(auth.memberId, cartResult.version, addressResult);
      setAddressNotice(delivery?.notice ?? null);
      setCart(cartResult.items);
      setCartVersion(cartResult.version);
      setPricing(cartResult.pricing);
      setAddresses(addressResult);
      setAddressId((current) => {
        if (delivery) return delivery.id;
        if (current !== null && addressResult.some((address) => address.addressId === current)) return current;
        return addressResult.find((address) => address.isDefault)?.addressId ?? addressResult[0]?.addressId ?? null;
      });
      setError(null);
      try {
        const couponResult = await couponApi.list();
        const availableCoupons = couponResult.filter((coupon) => coupon.status === "AVAILABLE");
        setCoupons(availableCoupons);
        const saved = drafts.takeCoupon(auth.memberId, cartResult.version, availableCoupons.map(coupon => coupon.memberCouponId));
        setCouponNotice(saved?.notice ?? null);
        setCouponId(current => {
          if (saved) return saved.id;
          return availableCoupons.some(coupon => coupon.memberCouponId === current) ? current : null;
        });
        setCouponError(null);
      } catch (reason) {
        drafts.saveCoupon(null);
        setCouponNotice(null);
        setCoupons([]);
        setCouponId(null);
        setCouponError(reason instanceof ApiError ? reason.message : "사용 가능한 쿠폰을 확인하지 못했습니다.");
      }
      return true;
    } catch (reason) {
      setCart(null);
      setCartVersion(null);
      setPricing(null);
      if (reason instanceof ApiError && reason.code === "AUTH_REQUIRED") {
        auth.markAnonymous();
        return false;
      }
      setError(withRequestReference(reason instanceof ApiError ? reason.message : "주문 정보를 불러오지 못했습니다.", reason));
      return false;
    }
  }, [auth, drafts]);

  useEffect(() => {
    const timer = window.setTimeout(() => void load(), 0);
    return () => window.clearTimeout(timer);
  }, [load, retry]);

  function chooseAddress(value: string) {
    setAddressNotice(null);
    setAddressId(Number(value) || null);
    key.current = null;
    keyIdentity.current = null;
    setResult(null);
  }

  function chooseCoupon(value: string) {
    setCouponNotice(null);
    setCouponId(Number(value) || null);
    key.current = null;
    keyIdentity.current = null;
    setResult(null);
  }

  async function checkout() {
    if (!addressId || !cart?.length || !coupons || busy) return;
    if (cart.some((item) => !item.purchasable)) {
      setError("구매할 수 없는 상품이 있습니다. 장바구니에서 상품 상태를 확인해 주세요.");
      return;
    }
    if (cartVersion === null) {
      setError("장바구니 버전을 확인하지 못했습니다. 다시 불러와 주세요.");
      return;
    }
    setBusy(true);
    setError(null);
    try {
      const identity = `${addressId}|${couponId ?? "none"}|${cartVersion}`;
      if (keyIdentity.current !== identity) {
        key.current = newIdempotencyKey();
        keyIdentity.current = identity;
      }
      const response = await auth.executeWithCsrf((csrf) => checkoutApi.create(addressId, csrf, key.current!, couponId ?? undefined, cartVersion));
      setResult(response);
      notifyCommerceChanged();
    } catch (reason) {
      if (reason instanceof ApiError && reason.code === "CART_CHANGED") {
        key.current = null;
        keyIdentity.current = null;
        setResult(null);
        setCartVersion(null);
        const refreshed = await load();
        setError(refreshed
          ? "장바구니가 변경되었습니다. 현재 장바구니를 확인한 뒤 다시 주문해 주세요."
          : "장바구니가 변경되었지만 최신 정보를 다시 불러오지 못했습니다. 장바구니를 다시 불러온 뒤 주문해 주세요.");
      } else if (reason instanceof ApiError && reason.code === "IDEMPOTENCY_KEY_CONFLICT") {
        key.current = null;
        keyIdentity.current = null;
        setResult(null);
        setError("주문 요청 정보가 이전 요청과 달라졌습니다. 새 주문으로 다시 시도해 주세요.");
      } else {
        // Network/unknown failures keep this key so the same request identity can replay safely.
        setError(withRequestReference(reason instanceof ApiError ? reason.message : "주문 결과를 확인하지 못했습니다. 같은 요청으로 다시 시도해 주세요.", reason));
        if (reason instanceof ApiError && ["INVENTORY_CONFLICT", "INVENTORY_INSUFFICIENT", "SKU_NOT_PURCHASABLE"].includes(reason.code)) void load();
      }
    } finally {
      setBusy(false);
    }
  }

  if (auth.status === "anonymous") return <AuthRequiredState title="로그인이 필요합니다." message="주문하려면 로그인해 주세요."><Link className="button button-primary" href={buildLoginHref("/checkout")}>로그인</Link></AuthRequiredState>;
  if (auth.status === "error") return <ErrorState title="로그인 상태를 확인할 수 없습니다." message={auth.errorMessage ?? "다시 시도해 주세요."} onRetry={() => void auth.refresh()} />;
  if (error && (!cart || !addresses)) return <ErrorState title="주문 정보를 불러오지 못했습니다." message={error} onRetry={() => setRetry((value) => value + 1)} />;
  if (!cart || !addresses || !pricing) return <LoadingState>주문 정보를 불러오고 있습니다.</LoadingState>;

  if (result) {
    const confirmedPricing = result.pricing ?? { ...pricing, paymentAmount: result.amount, finalAmount: result.amount };
    return <section className="checkout-success section-card"><p className="eyebrow">결제 단계</p><h1>결제 준비가 완료됐어요.</h1><p>아직 결제가 완료된 것은 아닙니다. {result.orderName} · 주문 번호 {result.orderNumber}의 결제수단과 약관을 확인해 주세요.</p><PriceSummary pricing={confirmedPricing} couponSelected={Boolean(couponId)} /><TossPaymentWidget checkout={result} /><Link className="button button-secondary" href={`/orders/${result.orderId}`}>결제 대기 주문 확인</Link></section>;
  }

  const unavailable = cart.filter((item) => !item.purchasable);
  const selectedCoupon = coupons?.find(coupon => coupon.memberCouponId === couponId);
  const couponStatus = !coupons ? "확인 중" : couponError ? "조회 실패" : selectedCoupon?.name
    ?? (coupons.length ? `${coupons.length}장 사용 가능` : "사용 가능 0장");
  const checkoutBlockReason = !cart.length ? "장바구니에 상품이 없어 주문을 준비할 수 없습니다."
    : !addresses.length ? "주문하려면 배송지를 추가해 주세요."
    : addressNotice ? addressNotice
    : !addressId ? "주문할 배송지를 선택해 주세요."
    : unavailable.length ? "구매할 수 없는 상품을 장바구니에서 확인해 주세요." : null;
  return <section>
    <header className="page-heading"><p className="eyebrow">주문/결제</p><h1>주문 정보 확인</h1><p>배송지와 상품, 예상 금액을 확인해 주세요.</p></header>
    {error ? <p className="error-summary" role="alert">{error}</p> : null}
    <div className="checkout-layout">
      <div className="checkout-main">
        <section className="checkout-step" aria-labelledby="checkout-address-title"><h2 id="checkout-address-title" tabIndex={-1}>01　배송지</h2>
          {addresses.length ? <fieldset><legend className="sr-only">받는 주소</legend>{addresses.map(address => <label key={address.addressId} className="radio-card"><input type="radio" name="checkout-address" checked={addressId === address.addressId} onChange={() => chooseAddress(String(address.addressId))} /><strong>{address.name || address.recipientName}{address.isDefault ? " · 기본 배송지" : ""}</strong><span>{address.recipientName} · {address.recipientPhone}</span><span>({address.postalCode}) {address.addressLine1} {address.addressLine2}</span></label>)}</fieldset> : <p className="field-help">배송지를 먼저 추가해 주세요.</p>}
          <Link className="text-link" href="/addresses?returnTo=%2Fcheckout" onNavigate={() => {
            const selectedAddress = addresses.find(address => address.addressId === addressId);
            if (selectedAddress && auth.memberId !== null && cartVersion !== null) {
              drafts.saveAddress(auth.memberId, cartVersion, selectedAddress);
            }
            drafts.saveCoupon(auth.memberId !== null && cartVersion !== null && selectedCoupon
              ? { memberId: auth.memberId, version: cartVersion, id: selectedCoupon.memberCouponId }
              : null);
          }}>{addresses.length ? "배송지 관리" : "배송지 추가 →"}</Link>
        </section>
        <section className="checkout-items" aria-labelledby="checkout-items-title"><div className="section-title"><h2 id="checkout-items-title" tabIndex={-1}>02　주문 상품</h2><span className="count-badge">{cart.length}개</span></div>{cart.length ? <ul className="checkout-item-list">{cart.map(item => <li key={item.skuId}><div className="checkout-item-copy"><strong>{item.productName}</strong><span>{item.skuName} · {item.quantity}개</span><span>옵션 단가 {formatPrice(item.unitPrice ?? item.price)}</span><span className={item.purchasable ? "cart-availability is-available" : "cart-availability is-unavailable"}>{item.purchasable ? "구매 가능" : `구매 불가 · 현재 재고 ${item.availableQuantity}개`}</span></div><div className="checkout-line-amount"><span>상품 금액</span><strong>{formatPrice(item.lineAmount)}</strong></div></li>)}</ul> : <div className="empty-callout">장바구니가 비어 있어요. <Link href="/products">상품을 먼저 담아주세요.</Link></div>}<Link className="text-link" href="/cart">장바구니에서 수량 변경</Link></section>
        <section className="checkout-step" aria-labelledby="checkout-coupons">
          <h2 id="checkout-coupons" tabIndex={-1}>03　쿠폰</h2>
          {!coupons ? <p className="field-help">쿠폰을 확인하고 있어요.</p> : couponError ?
            <p className="field-help">{couponError} 쿠폰 없이 주문을 진행할 수 있어요.</p> : coupons.length ? <> <label className="form-field"><span className="field-label">사용할 쿠폰</span><select className="input" value={couponId ?? ""} onChange={event => chooseCoupon(event.target.value)}><option value="">쿠폰 사용 안 함</option>{coupons.map(coupon => <option key={coupon.memberCouponId} value={coupon.memberCouponId}>{coupon.name} · {coupon.discountType === "PERCENTAGE" ? `${coupon.discountValue}% 할인` : formatPrice(coupon.discountValue)}</option>)}</select></label>
            <p className="field-help">선택한 쿠폰은 주문 준비 후 최종 결제 금액에 반영됩니다.</p>
          </> : <p className="field-help">사용할 수 있는 쿠폰이 없습니다.</p>}
        </section>
      </div>
      <aside className="checkout-summary">
        <h2>결제 예상 금액</h2>
        <div className="checkout-review-links">
          <a href="#checkout-items-title">주문 상품 {cart.length}개</a>
          <a href="#checkout-coupons"><span aria-live={couponNotice ? "off" : "polite"}>쿠폰 · {couponStatus}</span>{coupons?.length ? <strong>{couponNotice ? "다시 선택" : selectedCoupon ? "변경" : "선택"}</strong> : null}</a>
        </div>
        {couponNotice ? <p className="checkout-coupon-notice" role="status">{couponNotice}</p> : null}
        <PriceSummary pricing={pricing} couponSelected={Boolean(couponId)} />{checkoutBlockReason ? <div id="checkout-block-reason" className="checkout-block-reason" role="status"><p>{checkoutBlockReason}</p>{!cart.length ? <Link className="text-link" href="/products">상품 둘러보기 →</Link> : !addresses.length ? <Link className="text-link" href="/addresses?returnTo=%2Fcheckout">배송지 추가 →</Link> : !addressId ? <a className="text-link" href="#checkout-address-title">배송지 선택 →</a> : <Link className="text-link" href="/cart">장바구니 확인 →</Link>}</div> : null}<button className="button button-primary" type="button" aria-describedby={checkoutBlockReason ? "checkout-block-reason" : undefined} aria-busy={busy} disabled={!coupons || !cart.length || !addressId || unavailable.length > 0 || busy} onClick={() => void checkout()}>{busy ? "준비 중" : "주문 생성 및 결제 준비"}</button><p className="field-help">이 단계는 결제 완료가 아닙니다. 주문 준비가 끝나면 결제 화면으로 이어집니다.</p></aside>
    </div>
    {cart.length && addressId && unavailable.length === 0 ? <div className="mobile-transaction-bar"><strong>{formatPrice(pricing.paymentAmount)}</strong><button className="button button-primary" type="button" disabled={!coupons || busy} onClick={() => void checkout()}>{busy ? "준비 중" : "주문 생성 및 결제 준비"}</button></div> : null}
  </section>;
}
