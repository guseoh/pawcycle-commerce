"use client";

import Link from "next/link";
import { useReturnDrafts } from "@/components/customer-shell";
import { CommerceOverlay } from "@/components/commerce-overlay";
import { QuantityInput } from "@/components/quantity-input";
import { useCallback, useEffect, useState } from "react";
import { AuthRequiredState, EmptyState, ErrorState, LoadingState } from "@/components/async-state";
import { ApiError } from "@/lib/api";
import { useAuth } from "@/lib/auth-context";
import { cartApi, type CartItem, type PricingBreakdown } from "@/lib/cart-api";
import { buildLoginHref, cartQuantityErrorForMaximum, cartQuantityForUpdate, cartStockGuidance, formatPrice, notifyCommerceChanged } from "@/lib/frontend-utils";

type CartMutationError = { operation: "update" | "delete"; message: string };

export default function CartPage() {
  const auth = useAuth();
  const drafts = useReturnDrafts();
  const [cartVersion, setCartVersion] = useState<number | null>(null);
  const [returnNotice, setReturnNotice] = useState<string | null>(null);
  const [deleteCandidate, setDeleteCandidate] = useState<CartItem | null>(null);
  const [items, setItems] = useState<CartItem[] | null>(null);
  const [pricing, setPricing] = useState<PricingBreakdown | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [itemErrors, setItemErrors] = useState<Record<number, CartMutationError>>({});
  const [statusMessage, setStatusMessage] = useState<string | null>(null);
  const [busy, setBusy] = useState<number | null>(null);
  const [draft, setDraft] = useState<Record<number, string>>({});
  const [quantityErrors, setQuantityErrors] = useState<Record<number, string>>({});

  const load = useCallback((pending?: Record<number, { original: number; raw: string }>) => {
    void cartApi.get()
      .then((result) => {
        setItems(result.items);
        setPricing(result.pricing);
        setCartVersion(result.version);
        const saved = drafts.takeCart(auth.memberId, result.version);
        const quantities: Record<number, string> = {};
        const errors: Record<number, string> = {};
        for (const item of result.items) {
          const other = pending?.[item.skuId];
          const raw = other?.original === item.quantity ? other.raw : saved?.quantities?.[item.skuId];
          quantities[item.skuId] = String(item.quantity);
          if (raw === undefined || !cartStockGuidance(item).canAdjust) continue;
          quantities[item.skuId] = raw;
          const error = cartQuantityErrorForMaximum(raw, item.availableQuantity);
          if (error) errors[item.skuId] = error;
        }
        setDraft(quantities);
        setQuantityErrors(errors);
        setReturnNotice(saved?.notice ?? null);
        setLoadError(null);
      })
      .catch((reason: unknown) => {
        if (reason instanceof ApiError && reason.code === "AUTH_REQUIRED") {
          auth.markAnonymous();
          return;
        }
        setLoadError(reason instanceof ApiError ? reason.message : "장바구니를 불러오지 못했습니다.");
      });
  }, [auth, drafts]);

  useEffect(() => {
    if (auth.status === "authenticated") load();
  }, [auth.status, load]);

  function rememberQuantities(detailId: number) {
    if (!items || auth.memberId === null || cartVersion === null || busy !== null) return;
    const quantities: Record<number, string> = {};
    for (const { skuId, quantity } of items) {
      if (draft[skuId] !== undefined && draft[skuId] !== String(quantity)) quantities[skuId] = draft[skuId];
    }
    if (Object.keys(quantities).length) {
      drafts.saveCart({ memberId: auth.memberId, version: cartVersion, detailId, quantities });
    }
  }

  function updateDraft(skuId: number, raw: string, maximum: number) {
    setReturnNotice(null);
    setDraft((value) => ({ ...value, [skuId]: raw }));
    const validationError = cartQuantityErrorForMaximum(raw, maximum);
    setQuantityErrors((value) => {
      if (validationError) return { ...value, [skuId]: validationError };
      const next = { ...value };
      delete next[skuId];
      return next;
    });
  }

  async function applyQuantity(item: CartItem) {
    if (busy !== null) return;
    const raw = draft[item.skuId] ?? String(item.quantity);
    const quantity = cartQuantityForUpdate(raw, item.availableQuantity);
    if (quantity === null) {
      setQuantityErrors((value) => ({ ...value, [item.skuId]: cartQuantityErrorForMaximum(raw, item.availableQuantity)! }));
      return;
    }
    setBusy(item.skuId);
    setItemErrors((current) => { const next = { ...current }; delete next[item.skuId]; return next; });
    try {
      await auth.executeWithCsrf((csrf) => cartApi.update(item.skuId, quantity, csrf));
      notifyCommerceChanged();
      const pending: Record<number, { original: number; raw: string }> = {};
      for (const other of items ?? []) {
        const raw = draft[other.skuId];
        if (other.skuId !== item.skuId && raw !== undefined && raw !== String(other.quantity)) {
          pending[other.skuId] = { original: other.quantity, raw };
        }
      }
      load(pending);
      setStatusMessage(`${item.productName} 수량을 ${quantity}개로 바꿨어요. 금액을 다시 계산했습니다.`);
    } catch (reason) {
      if (reason instanceof ApiError && reason.code === "CART_CHANGED") {
        load();
        setStatusMessage("다른 화면에서 장바구니가 변경됐어요. 최신 상품과 금액을 다시 불러왔습니다. 다시 확인해 주세요.");
      } else setItemErrors((current) => ({ ...current, [item.skuId]: { operation: "update", message: reason instanceof ApiError ? reason.message : "수량을 바꾸지 못했어요. 기존 수량은 그대로예요." } }));
    } finally {
      setBusy(null);
    }
  }

  async function remove(item: CartItem) {
    if (busy !== null) return;
    setBusy(item.skuId);
    setItemErrors((current) => { const next = { ...current }; delete next[item.skuId]; return next; });
    try {
      await auth.executeWithCsrf((csrf) => cartApi.remove(item.skuId, csrf));
      notifyCommerceChanged();
      load();
      setStatusMessage(`${item.productName}을 장바구니에서 삭제했어요. 금액을 다시 계산했습니다.`);
    } catch (reason) {
      setItemErrors((current) => ({ ...current, [item.skuId]: { operation: "delete", message: reason instanceof ApiError ? reason.message : "상품을 삭제하지 못했어요. 기존 장바구니는 그대로예요." } }));
    } finally {
      setBusy(null);
    }
  }

  const hasUnappliedQuantity = items?.some(item => (draft[item.skuId] ?? String(item.quantity)) !== String(item.quantity)) ?? false;
  const unavailableItems = items?.filter((item) => !item.purchasable) ?? [];

  const blocked = unavailableItems.length > 0;
  const allSoldOut = blocked && unavailableItems.length === items?.length && unavailableItems.every(item => item.availableQuantity === 0);

  if (auth.status === "anonymous") return <AuthRequiredState title="로그인이 필요합니다." message="장바구니를 보려면 로그인해 주세요."><Link className="button button-primary" href={buildLoginHref("/cart")}>로그인</Link></AuthRequiredState>;
  if (auth.status === "error") return <ErrorState title="로그인 상태를 확인할 수 없습니다." message={auth.errorMessage ?? "다시 시도해 주세요."} onRetry={() => void auth.refresh()} />;
  if (items === null && !loadError) return <LoadingState>장바구니를 불러오고 있습니다.</LoadingState>;
  if (loadError) return <ErrorState title="장바구니를 불러오지 못했습니다." message={loadError} onRetry={() => load()} />;

  return <section>
    <header className="page-heading"><p className="eyebrow">장바구니</p><h1>장바구니</h1><p>상품 옵션, 수량, 현재 가격과 구매 가능 상태를 확인하세요.</p></header>
    {unavailableItems.length > 0 ? <p className="error-summary" role="alert">{allSoldOut ? "담은 상품이 모두 품절됐어요. 다른 상품을 둘러보세요." : "구매할 수 없는 상품이 있어요. 상품별 안내를 확인해 주세요."}</p> : null}
    {returnNotice ? <p className="provider-block" role="status">{returnNotice}</p> : null}
    {statusMessage ? <p className="notice-success" role="status">{statusMessage}</p> : null}
    {hasUnappliedQuantity ? <p className="provider-block" role="status">{blocked ? "수량을 적용하면 표시 금액이 갱신됩니다." : "수량을 적용하면 상품 금액과 예상 결제 금액이 바뀝니다."}</p> : null}
    <div className="cart-layout">
      <section className="section-card cart-items-panel" aria-labelledby="cart-items-title">
        <div className="section-title"><h2 id="cart-items-title">담은 상품 <span className="count-badge">{items?.length ?? 0}</span></h2></div>
        {items?.length ? <ul className="cart-item-list">{items.map((item) => {
          const { canAdjust, message: stockMessage } = cartStockGuidance(item);
          const quantityChanged = draft[item.skuId] !== undefined && draft[item.skuId] !== String(item.quantity);
          const itemError = itemErrors[item.skuId];
          const error = quantityErrors[item.skuId] || itemError?.message;
          const errorId = `cart-quantity-error-${item.skuId}`;
          return <li className="cart-item" key={item.skuId}>
            <div className="cart-item-main"><Link href={`/products/${item.productId}`} onNavigate={() => rememberQuantities(item.productId)}><strong>{item.productName}</strong></Link><span className="cart-sku">{item.skuName}</span><span className="cart-unit-price">옵션 단가 {formatPrice(item.unitPrice ?? item.price)}</span><span className={`cart-availability${item.purchasable ? " is-available" : " is-unavailable"}`}>{allSoldOut ? "현재 품절입니다." : stockMessage}</span><div className="cart-line-amount"><span>{quantityChanged ? "변경 전 상품 금액" : "상품 금액"}</span><strong className="cart-price">{formatPrice(item.lineAmount)}</strong></div></div>
            <div className="cart-item-controls">
              {canAdjust ? <label htmlFor={`cart-quantity-${item.skuId}`}>수량
                <QuantityInput id={`cart-quantity-${item.skuId}`} value={draft[item.skuId] ?? String(item.quantity)}
                  disabled={busy === item.skuId} max={item.availableQuantity > 0 ? item.availableQuantity : undefined}
                  invalid={Boolean(error)} describedBy={error ? errorId : undefined}
                  onChange={(nextValue) => updateDraft(item.skuId, nextValue, item.availableQuantity)} />
              </label> : <span>수량 {item.quantity}개</span>}
              {error ? <p id={errorId} className="field-error" role="alert">{error} {itemError && !quantityErrors[item.skuId] && (itemError.operation === "delete" || canAdjust) ?
                <button type="button" className="button button-secondary" disabled={busy !== null} onClick={() => void (itemErrors[item.skuId].operation === "delete" ? remove(item) : applyQuantity(item))}>다시 시도</button> : null}</p> : null}
              <div className="button-row">
                {canAdjust ? <button className={`button ${quantityChanged && !error ? "button-primary" : "button-secondary"}`} type="button" disabled={busy !== null || quantityErrors[item.skuId] !== undefined} onClick={() => void applyQuantity(item)}>{busy === item.skuId ? "계산 중" : "수량 적용"}</button> : null}
                <button className="button button-danger" type="button" disabled={busy !== null} aria-label={`${item.productName} 삭제`} onClick={() => setDeleteCandidate(item)}>삭제</button>
              </div>
            </div>
          </li>;
        })}</ul> : <EmptyState headingLevel={3} title="장바구니가 비어 있어요." message="필요한 상품을 담으면 여기에서 수량과 금액을 확인할 수 있어요.">
          <Link className="button button-primary" href="/products">상품 둘러보기</Link>
        </EmptyState>}
      </section>
      {items?.length ? <aside className="section-card cart-summary" aria-labelledby="cart-summary-title">
        <p className="eyebrow">{blocked ? "주문 불가" : "주문 준비"}</p>
        <h2 id="cart-summary-title">{allSoldOut ? "전체 상품 품절" : blocked ? "상품 확인이 필요해요" : "현재 주문 금액"}</h2>
        {blocked ? <p id="cart-checkout-blocked-reason" className="field-help">{allSoldOut ? "현재 주문할 수 있는 상품이 없습니다." : "상품별 안내에 따라 수량을 조정하거나 상품을 삭제해 주세요."} 아래 금액에는 구매할 수 없는 상품도 포함됩니다.</p> : null}
        {pricing ? <dl className="price-summary"><div><dt>상품 금액</dt><dd>{formatPrice(pricing.originalAmount)}</dd></div><div><dt>할인</dt><dd>{pricing.discountAmount ? `-${formatPrice(pricing.discountAmount)}` : formatPrice(0)}</dd></div><div><dt>배송비</dt><dd>{pricing.shippingFee ? formatPrice(pricing.shippingFee) : "무료"}</dd></div><div className={blocked ? undefined : "price-summary-total"}><dt>{blocked ? (hasUnappliedQuantity ? "변경 전 담긴 상품 기준 금액" : "담긴 상품 기준 금액") : hasUnappliedQuantity ? "변경 전 예상 금액" : "예상 결제 금액"}</dt><dd>{formatPrice(pricing.paymentAmount)}</dd></div></dl> : null}
        {!blocked ? <p className="field-help">쿠폰·주소·재고와 최종 결제 금액은 주문 직전에 다시 확인합니다.</p> : null}
        {allSoldOut ? <Link className="button button-primary" href="/products">상품 둘러보기</Link> :
          blocked || hasUnappliedQuantity ? <>
            <button className="button button-primary" type="button" disabled aria-describedby="cart-checkout-blocked-reason">장바구니 전체 주문하기</button>
            {!blocked ? <p id="cart-checkout-blocked-reason" className="field-help">변경한 수량을 먼저 적용해 주세요.</p> : null}
          </> : <Link className="button button-primary" href="/checkout">장바구니 전체 주문하기</Link>}
      </aside> : null}
    </div>
    {items?.length && unavailableItems.length === 0 && !hasUnappliedQuantity && pricing ? <div className="mobile-transaction-bar"><strong>총 {items.reduce((total, item) => total + item.quantity, 0)}개 · {formatPrice(pricing.paymentAmount)}</strong><Link className="button button-primary" href="/checkout">전체 주문하기</Link></div> : null}
    {deleteCandidate ? <CommerceOverlay label="장바구니 상품 삭제" className="confirmation-dialog" onClose={() => setDeleteCandidate(null)}><h2>상품을 삭제할까요?</h2><p>{deleteCandidate.productName}</p><div className="button-row"><button className="button button-secondary" autoFocus onClick={() => setDeleteCandidate(null)}>취소</button><button className="button button-danger" onClick={() => { const item = deleteCandidate; setDeleteCandidate(null); void remove(item); }}>삭제</button></div></CommerceOverlay> : null}
  </section>;
}
