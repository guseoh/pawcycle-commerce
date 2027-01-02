"use client";

import Link from "next/link";
import { useEffect, useRef, useState } from "react";
import { ApiError, type ProductSummary } from "@/lib/api";
import { useAuth } from "@/lib/auth-context";
import { cartApi } from "@/lib/cart-api";
import { wishlistApi } from "@/lib/wishlist-api";
import { buildLoginHref, formatPrice, notifyCommerceChanged, userFacingCatalogLabel } from "@/lib/frontend-utils";

type WishlistCacheEntry = { ids: Set<number> | null; request: Promise<Set<number>> | null };
const wishlistByMember = new Map<number, WishlistCacheEntry>();

function wishlistEntry(memberId: number): WishlistCacheEntry {
  const existing = wishlistByMember.get(memberId);
  if (existing) return existing;
  const created: WishlistCacheEntry = { ids: null, request: null };
  wishlistByMember.set(memberId, created);
  return created;
}

function loadWishlist(memberId: number): Promise<Set<number>> {
  const entry = wishlistEntry(memberId);
  if (entry.ids) return Promise.resolve(entry.ids);
  if (!entry.request) {
    const request = wishlistApi.list().then((result) => {
      const current = wishlistByMember.get(memberId);
      const ids = new Set(result.items.map((item) => item.productId));
      if (current?.request === request) { current.ids = ids; current.request = null; }
      return ids;
    }).catch((error: unknown) => {
      const current = wishlistByMember.get(memberId);
      if (current?.request === request) current.request = null;
      throw error;
    });
    entry.request = request;
  }
  return entry.request;
}

let changeListenerInstalled = false;
function ensureWishlistInvalidationListener() {
  if (changeListenerInstalled || typeof window === "undefined") return;
  changeListenerInstalled = true;
  window.addEventListener("pawcycle-commerce-changed", () => {
    wishlistByMember.forEach((entry) => { entry.ids = null; entry.request = null; });
  });
}

export function CatalogImage({ src, alt, className = "", eager = false }: { src: string | null; alt: string; className?: string; eager?: boolean }) {
  const [failedSource, setFailedSource] = useState<string | null>(null);
  return src && failedSource !== src
    ? <img src={src} alt={alt} className={className} loading={eager ? "eager" : "lazy"} onError={() => setFailedSource(src)} />
    : <span className={`image-placeholder ${className}`} role={alt ? "img" : undefined} aria-label={alt ? `${alt}: 상품 이미지를 준비 중입니다` : undefined} aria-hidden={alt ? undefined : true}><span>이미지 준비 중</span></span>;
}

export function CatalogPrice({ price, compareAtPrice, discountRate, perItem }: { perItem?: boolean; price: number | null; compareAtPrice?: number | null; discountRate?: number | null }) {
  return <span className="catalog-price">
    {perItem && price !== null ? <span className="unit-label">개당</span> : null}
    <strong>{price === null ? "가격 확인 필요" : formatPrice(price)}</strong>
    {compareAtPrice != null && price != null && compareAtPrice > price ? <del><span className="sr-only">원가 </span>{formatPrice(compareAtPrice)}</del> : null}
    {discountRate != null && discountRate > 0 ? <span className="catalog-discount"><span className="sr-only">할인율 </span>{discountRate}%</span> : null}
  </span>;
}

function CatalogWishlistButton({ productId, productName }: { productId: number; productName: string }) {
  const auth = useAuth();
  const [saved, setSaved] = useState(false);
  const [loadedFor, setLoadedFor] = useState<number | null>(null);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState<string | null>(null);
  const [refreshKey, setRefreshKey] = useState(0);
  const refreshVersion = useRef(0);

  useEffect(() => {
    ensureWishlistInvalidationListener();
    const onCommerceChanged = () => { refreshVersion.current += 1; setLoadedFor(null); setRefreshKey((value) => value + 1); };
    window.addEventListener("pawcycle-commerce-changed", onCommerceChanged);
    return () => window.removeEventListener("pawcycle-commerce-changed", onCommerceChanged);
  }, []);

  useEffect(() => {
    if (auth.status !== "authenticated" || auth.memberId === null) return;
    let active = true;
    const memberId = auth.memberId;
    const observedVersion = refreshVersion.current;
    void loadWishlist(memberId).then((ids) => {
      if (active && refreshVersion.current === observedVersion && auth.memberId === memberId) {
        setSaved(ids.has(productId));
        setLoadedFor(memberId);
      }
    }).catch((error: unknown) => {
      if (!active || refreshVersion.current !== observedVersion || auth.memberId !== memberId) return;
      if (error instanceof ApiError && error.code === "AUTH_REQUIRED") { auth.markAnonymous(); return; }
      setMessage("위시 상태를 확인하지 못했어요.");
      setLoadedFor(memberId);
    });
    return () => { active = false; };
  }, [auth, auth.memberId, auth.status, productId, refreshKey]);

  useEffect(() => {
    if (!message) return;
    const timer = window.setTimeout(() => setMessage(null), 3500);
    return () => window.clearTimeout(timer);
  }, [message]);

  if (auth.status === "anonymous") return <Link href={buildLoginHref(`/products/${productId}`)} aria-label={`${productName} 찜, 로그인 필요`}><HeartIcon saved={false} /></Link>;
  const pending = loadedFor !== auth.memberId || busy;
  return <>
    <button type="button"
      aria-pressed={loadedFor === auth.memberId ? saved : undefined}
      aria-label={`${productName} 찜`}
      disabled={auth.status !== "authenticated"}
      aria-disabled={pending || undefined}
      aria-busy={pending} onClick={() => {
      if (auth.status !== "authenticated" || pending) return;
      setBusy(true); setMessage(null);
      const memberId = auth.memberId;
      void auth.executeWithCsrf((csrf) => saved ? wishlistApi.remove(productId, csrf) : wishlistApi.add(productId, csrf)).then(() => {
        const next = !saved;
        setSaved(next);
        const entry = memberId === null ? null : wishlistEntry(memberId);
        if (entry?.ids) { if (next) entry.ids.add(productId); else entry.ids.delete(productId); }
        setMessage(next ? "찜한 상품에 추가했어요." : "찜을 해제했어요.");
        notifyCommerceChanged();
      }).catch((error: unknown) => {
        if (error instanceof ApiError && error.code === "AUTH_REQUIRED") auth.markAnonymous();
        setMessage(error instanceof ApiError ? error.message : "위시리스트를 변경하지 못했어요.");
      }).finally(() => setBusy(false));
    }}>{pending ? <span aria-hidden="true">…</span> : <HeartIcon saved={saved} />}</button>
    {message ? <span className="catalog-card-message" role="status">{message}</span> : null}
  </>;
}

function CatalogQuickPurchase({ product, productName, href }: { product: ProductSummary; productName: string; href: string }) {
  const auth = useAuth();
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState<string | null>(null);
  const [messageKind, setMessageKind] = useState<"success" | "error">("success");
  const singleSku = product.skuPriceSummary.skuPrices.length === 1 ? product.skuPriceSummary.skuPrices[0] : null;

  if (!product.purchasable) return null;
  if (!singleSku) return <Link className="button button-secondary" href={href}>옵션 선택</Link>;
  if (auth.status !== "authenticated") return <Link className="button button-secondary" href={href}>상품 보기</Link>;

  return <>
    <button className="button button-secondary" type="button" aria-disabled={busy || undefined} aria-busy={busy} onClick={() => {
      if (busy) return;
      setBusy(true); setMessage(null);
      void auth.executeWithCsrf((csrf) => cartApi.add(singleSku.skuId, 1, csrf)).then(() => {
        setMessageKind("success");
        setMessage(`${productName} 1개를 장바구니에 담았어요.`);
        notifyCommerceChanged();
      }).catch((error: unknown) => {
        if (error instanceof ApiError && error.code === "AUTH_REQUIRED") auth.markAnonymous();
        setMessageKind("error");
        setMessage(error instanceof ApiError ? error.message : "장바구니에 담지 못했어요.");
      }).finally(() => setBusy(false));
    }}>{busy ? "담는 중…" : "바로 담기"}</button>
    {message ? <span className="catalog-card-message" data-state={messageKind} role={messageKind === "error" ? "alert" : "status"}>{message}</span> : null}
  </>;
}

function HeartIcon({ saved }: { saved: boolean }) {
  return <svg viewBox="0 0 24 24" aria-hidden="true" fill={saved ? "currentColor" : "none"} stroke="currentColor" strokeWidth="1.75"><path d="M12 20s-8-4.8-8-11a4.5 4.5 0 0 1 8-2.8A4.5 4.5 0 0 1 20 9c0 6.2-8 11-8 11Z" /></svg>;
}

export function CatalogProductCard({ product, compareSelected = false, onCompare }: { product: ProductSummary; compareSelected?: boolean; onCompare?: () => void }) {
  const productName = userFacingCatalogLabel(product.name, "상품");
  const href = `/products/${product.productId}`;
  return <article className="catalog-product-card" data-product-id={product.productId}>
    <Link className="catalog-image-link" href={href} aria-label={`${productName} 상품 상세 보기`}><div className="product-card-media"><CatalogImage src={product.thumbnailUrl} alt="" className="product-thumbnail" />{!product.purchasable ? <span className="catalog-sold-out">구매 불가</span> : null}</div></Link>
    <div className="catalog-wishlist-control"><CatalogWishlistButton productId={product.productId} productName={productName} /></div>
    <div className="catalog-card-copy catalog-card-details">
      {product.brand ? <p className="catalog-brand" title={product.brand.name}>{product.brand.name}</p> : null}
      <h3><Link className="catalog-title-link" href={href}>{productName}</Link></h3>
      <div className="catalog-price-block"><CatalogPrice price={product.representativePrice} compareAtPrice={product.compareAtPrice} discountRate={product.discountRate} />{product.skuPriceSummary.skuPrices.length > 1 ? <span className="catalog-price-caption">옵션별 가격은 상세에서 확인</span> : null}</div>
      <div className="catalog-card-facts">{product.reviewCount > 0 && product.averageRating != null ? <p className="catalog-rating"><span aria-hidden="true">★ </span><span className="sr-only">평점 </span>{product.averageRating}<span className="catalog-rating-count"> · 리뷰 {product.reviewCount.toLocaleString()}개</span></p> : null}
      <div className="card-meta">{product.hasSubscribableSku ? <span className="tag">정기배송 가능</span> : null}</div></div>
    </div>
    <footer className="catalog-card-utilities">
    {onCompare ? <div className="catalog-card-actions"><label className="compare-toggle"><input type="checkbox" checked={compareSelected} onChange={onCompare} aria-label={`${productName} 비교에 담기`} />비교에 담기</label></div> : null}
    <div className="catalog-quick-purchase"><CatalogQuickPurchase product={product} productName={productName} href={href} /></div>
    </footer>
  </article>;
}
