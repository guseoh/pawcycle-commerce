"use client";

import Link from "next/link";
import { useRouter } from "next/navigation";
import { useCallback, useEffect, useState } from "react";
import { EmptyState, ErrorState, LoadingState } from "@/components/async-state";
import { ApiError } from "@/lib/api";
import { useAuth } from "@/lib/auth-context";
import { buildLoginHref, formatIsoLocalDate, formatPrice, formatSubscriptionStatus } from "@/lib/frontend-utils";
import { subscriptionApi, type Page, type SubscriptionSummary } from "@/lib/subscription-api";

export function SubscriptionList({ basePath = "/subscriptions" }: { basePath?: string }) {
  const auth = useAuth();
  const router = useRouter();
  const [result, setResult] = useState<Page<SubscriptionSummary> | null>(null);
  const [page, setPage] = useState(0);
  const [message, setMessage] = useState<string | null>(null);
  const [requestKey, setRequestKey] = useState(0);

  const load = useCallback(() => {
    setResult(null); setMessage(null); setRequestKey((key) => key + 1);
  }, []);

  useEffect(() => { if (auth.status === "anonymous") router.replace(buildLoginHref(basePath)); }, [auth.status, router, basePath]);
  useEffect(() => {
    if (auth.status !== "authenticated") return;
    let active = true;
    void subscriptionApi.subscriptions.list(page).then(({ body }) => { if (active) setResult(body); }).catch((error: unknown) => {
      if (!active) return;
      if (error instanceof ApiError && error.code === "AUTH_REQUIRED") { auth.markAnonymous(); router.replace(buildLoginHref(basePath)); return; }
      setMessage(error instanceof ApiError ? error.message : "내 정기배송을 불러오지 못했습니다.");
    });
    return () => { active = false; };
  }, [auth, basePath, page, requestKey, router]);

  if (auth.status === "error") return <ErrorState title="로그인 상태를 확인할 수 없습니다." message={auth.errorMessage ?? "다시 시도해 주세요."} onRetry={() => void auth.refresh()} />;
  if (auth.status === "loading" || auth.status === "anonymous" || !result && !message) return <LoadingState>내 정기배송을 불러오고 있습니다.</LoadingState>;
  if (message) return <ErrorState title="내 정기배송을 불러오지 못했습니다." message={message} onRetry={load} />;

  const groups = (["ACTIVE", "PAUSED", "CANCELED"] as const).map((status) => ({ status, items: result?.items.filter((subscription) => subscription.status === status) ?? [] })).filter((group) => group.items.length);
  return <>
    <header className="page-heading"><h1>내 정기배송</h1>{result?.items.length ? <><p>다음 주문일과 배송 주기를 확인하세요. 변경하려면 상세 보기를 선택하세요.</p><Link className="button button-secondary" href="/subscriptions/new">새 정기배송 직접 시작</Link></> : null}</header>
    {result?.items.length === 0 ? <EmptyState title="아직 시작한 정기배송이 없어요." message="일반 구매와 달리 선택한 플랜을 정해진 주기에 맞춰 받을 수 있어요.">
      <Link className="button button-primary" href="/subscriptions/new">새 정기배송 시작</Link>
    </EmptyState> : <>{groups.map((group) => <section className="subscription-group" key={group.status} aria-labelledby={`subscription-group-${group.status}`}><h2 id={`subscription-group-${group.status}`}>{group.status === "ACTIVE" ? "진행 중" : group.status === "PAUSED" ? "일시정지" : "종료"}</h2><div className="subscription-list">{group.items.map((subscription) => <article className="subscription-row" key={subscription.subscriptionId}><div className="subscription-row-main"><span className="status-badge">{formatSubscriptionStatus(subscription.status)}</span><h3>{subscription.pet?.name ?? "기존 정기배송"}</h3></div><dl className="subscription-row-fact"><dt>다음 주문 예정일</dt><dd>{subscription.nextScheduledDate ? formatIsoLocalDate(subscription.nextScheduledDate) : "예정 없음"}</dd></dl><dl className="subscription-row-fact"><dt>주기 · 패키지 금액</dt><dd>{subscription.currentSnapshot.deliveryCycleWeeks}주마다 · {formatPrice(subscription.currentSnapshot.packagePriceKrw)}</dd></dl><Link className="button button-secondary" aria-label={`${subscription.pet?.name ?? "정기배송"} 상세 보기`} href={`${basePath}/${subscription.subscriptionId}`}>상세 보기</Link></article>)}</div></section>)}<nav className="button-row subscription-pagination" data-single-page={(result?.totalElements ?? 0) <= (result?.size || 20)} aria-label="내 정기배송 목록 페이지"><button className="button button-secondary" type="button" disabled={page === 0} onClick={() => setPage((current) => current - 1)}>이전 페이지</button><span>{page + 1} / {Math.max(1, Math.ceil((result?.totalElements ?? 0) / (result?.size || 20)))}</span><button className="button button-secondary" type="button" disabled={!result || (page + 1) * result.size >= result.totalElements} onClick={() => setPage((current) => current + 1)}>다음 페이지</button></nav></>}
  </>;
}
