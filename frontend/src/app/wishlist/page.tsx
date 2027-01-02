"use client";

import Link from "next/link";
import { useCallback, useEffect, useRef, useState } from "react";
import { AuthRequiredState, EmptyState, ErrorState, LoadingState } from "@/components/async-state";
import { ApiError } from "@/lib/api";
import { useAuth } from "@/lib/auth-context";
import { wishlistApi, type WishlistItem } from "@/lib/wishlist-api";
import { buildLoginHref, formatDateTime, notifyCommerceChanged } from "@/lib/frontend-utils";

export default function WishlistPage() {
  const auth = useAuth();
  if (auth.status === "anonymous") return <AuthRequiredState title="로그인이 필요해요." message="찜한 상품은 로그인한 계정에 상품을 저장하는 기능이에요. 로그인 후 다시 저장해 주세요."><Link className="button button-primary" href={buildLoginHref("/wishlist")}>로그인하기</Link></AuthRequiredState>;
  if (auth.status === "error") return <ErrorState title="로그인 상태를 확인할 수 없습니다." message={auth.errorMessage ?? "다시 시도해 주세요."} onRetry={() => void auth.refresh()} />;
  if (auth.status !== "authenticated" || auth.memberId === null) return <LoadingState>찜한 상품을 불러오고 있습니다.</LoadingState>;
  return <WishlistForMember key={auth.memberId} />;
}

function WishlistForMember() {
  const auth = useAuth();
  const { markAnonymous } = auth;
  const [items, setItems] = useState<WishlistItem[] | null>(null);
  const [listError, setListError] = useState<string | null>(null);
  const [itemErrors, setItemErrors] = useState<Record<number, string>>({});
  const [busy, setBusy] = useState<number | null>(null);
  const [removed, setRemoved] = useState<WishlistItem | null>(null);
  const [undoError, setUndoError] = useState<string | null>(null);
  const [removeBlockedMessage, setRemoveBlockedMessage] = useState<string | null>(null);
  const [undoHovered, setUndoHovered] = useState(false);
  const [undoFocused, setUndoFocused] = useState(false);
  const nearbyId = useRef<number | undefined>(undefined);
  const undoTimerRef = useRef<number | null>(null);
  const activeRef = useRef(false);
  const requestRef = useRef(0);

  const load = useCallback(() => {
    const request = ++requestRef.current;
    void wishlistApi.list().then((result) => {
      if (!activeRef.current || request !== requestRef.current) return;
      setItems(result.items); setListError(null);
    }).catch((reason: unknown) => {
      if (!activeRef.current || request !== requestRef.current) return;
      if (reason instanceof ApiError && reason.code === "AUTH_REQUIRED") { markAnonymous(); return; }
      setItems(null); setListError(reason instanceof ApiError ? reason.message : "찜한 상품을 불러오지 못했습니다.");
    });
  }, [markAnonymous]);

  useEffect(() => {
    activeRef.current = true;
    const timer = window.setTimeout(load, 0);
    return () => { activeRef.current = false; requestRef.current += 1; window.clearTimeout(timer); };
  }, [load]);

  useEffect(() => {
    if (!removed || undoError || undoHovered || undoFocused || busy !== null) return;
    const timer = window.setTimeout(() => { undoTimerRef.current = null; setRemoved(null); }, 6000);
    undoTimerRef.current = timer;
    return () => { window.clearTimeout(timer); if (undoTimerRef.current === timer) undoTimerRef.current = null; };
  }, [busy, removed, undoError, undoFocused, undoHovered]);

  function focusItem(id?: number) {
    const link = document.querySelector<HTMLElement>(`.wishlist-row[data-product-id="${id}"] a`);
    (link ?? document.getElementById("wishlist-title"))?.focus();
  }

  function dismissUndo() {
    if (undoTimerRef.current !== null) window.clearTimeout(undoTimerRef.current);
    undoTimerRef.current = null;
    setRemoved(null);
    setUndoError(null);
    setUndoFocused(false);
    setUndoHovered(false);
    setRemoveBlockedMessage(null);
  }

  async function remove(item: WishlistItem) {
    if (busy !== null) return;
    if (undoTimerRef.current !== null) { window.clearTimeout(undoTimerRef.current); undoTimerRef.current = null; }
    setRemoveBlockedMessage(null);
    setBusy(item.productId); setItemErrors((current) => { const next = { ...current }; delete next[item.productId]; return next; });
    try {
      await auth.executeWithCsrf((csrf) => wishlistApi.remove(item.productId, csrf));
      setItems((current) => current?.filter((candidate) => candidate.productId !== item.productId) ?? []);
      setRemoved(item); setUndoError(null); notifyCommerceChanged();
      const index = items?.findIndex(candidate => candidate.productId === item.productId) ?? -1;
      nearbyId.current = (items?.[index + 1] ?? items?.[index - 1])?.productId;
      requestAnimationFrame(() => focusItem(nearbyId.current));
    } catch (reason) {
      if (reason instanceof ApiError && reason.code === "AUTH_REQUIRED") { markAnonymous(); return; }
      setItemErrors((current) => ({ ...current, [item.productId]: reason instanceof ApiError ? reason.message : "상품을 제거하지 못했어요. 기존 목록은 그대로예요." }));
    } finally { setBusy(null); }
  }

  async function undo() {
    if (!removed || busy !== null) return;
    const item = removed;
    if (undoTimerRef.current !== null) { window.clearTimeout(undoTimerRef.current); undoTimerRef.current = null; }
    setBusy(item.productId); setUndoError(null);
    try {
      await auth.executeWithCsrf((csrf) => wishlistApi.add(item.productId, csrf));
      setItems((current) => current?.some((candidate) => candidate.productId === item.productId) ? current : [...(current ?? []), item]);
      dismissUndo();
      notifyCommerceChanged();
      requestAnimationFrame(() => focusItem(item.productId));
    } catch (reason) {
      if (reason instanceof ApiError && reason.code === "AUTH_REQUIRED") { markAnonymous(); }
      setUndoError(reason instanceof ApiError ? reason.message : "다시 저장하지 못했어요. 다시 시도해 주세요.");
    } finally { setBusy(null); }
  }

  if (items === null && !listError) return <LoadingState>찜한 상품을 불러오고 있습니다.</LoadingState>;
  if (listError) return <ErrorState title="찜한 상품을 불러오지 못했습니다." message={listError} onRetry={load} />;
  return <section className="wishlist-page"><header className="page-heading"><p className="eyebrow">찜한 상품</p><h1 id="wishlist-title" tabIndex={-1}>찜한 상품</h1><p>저장한 상품 {items?.length ?? 0}개를 확인하고 상품 상세로 이동할 수 있어요.</p></header>
    {removeBlockedMessage ? <p className="field-help" role="status">{removeBlockedMessage}</p> : null}
    {items?.length ? <ul className="wishlist-list">{items.map((item) => <li className="wishlist-row" key={item.productId} data-product-id={item.productId}><div><h2>{item.productName}</h2><p>저장한 시점 <time dateTime={item.createdAt}>{formatDateTime(item.createdAt, "Asia/Seoul")}</time></p>{itemErrors[item.productId] ? <p className="field-error" role="alert">{itemErrors[item.productId]} <button type="button" onClick={() => void remove(item)}>다시 시도</button></p> : null}</div><div className="button-row"><Link className="button button-secondary" href={`/products/${item.productId}`} aria-label={`${item.productName} 상품 보기`}>상품 보기</Link><button className="button button-danger wishlist-remove" type="button" disabled={busy !== null} aria-label={`${item.productName} 찜한 상품에서 제거`} onClick={() => void remove(item)}>{busy === item.productId ? "제거 중" : "찜 해제"}</button></div></li>)}</ul> : <EmptyState title="저장한 상품이 없어요." message="상품의 하트를 누르면 여기에 모아 볼 수 있어요.">
      <Link className="button button-primary" href="/products">상품 둘러보기</Link>
    </EmptyState>}
    {items?.length ? <Link className="text-link" href="/products">계속 쇼핑하기</Link> : null}
    {removed ? <aside className="wishlist-undo-toast" role={undoError ? "alert" : "status"} aria-live="polite"
      onMouseEnter={() => setUndoHovered(true)}
      onMouseLeave={() => setUndoHovered(false)}
      onFocus={() => setUndoFocused(true)}
      onBlur={event => {
        if (!event.currentTarget.contains(event.relatedTarget)) setUndoFocused(false);
      }}>
      <p>{undoError ?? `${removed.productName}을 찜한 상품에서 제거했어요.`}</p>
      <button className="button button-secondary" type="button" disabled={busy !== null} aria-label={`${removed.productName} 다시 저장`} onClick={() => void undo()}>{busy === removed.productId ? "저장 중" : undoError ? "다시 저장" : "되돌리기"}</button>
      <button className="icon-button" type="button" aria-label="알림 닫기" onClick={() => {
        dismissUndo();
        focusItem(nearbyId.current);
      }}>닫기</button>
    </aside> : null}
  </section>;
}
