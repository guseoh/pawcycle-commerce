"use client";

import Link from "next/link";
import { useCallback, useEffect, useRef, useState } from "react";
import { AuthRequiredState, ErrorState, LoadingState } from "@/components/async-state";
import { ApiError } from "@/lib/api";
import { useAuth } from "@/lib/auth-context";
import { billingApi, type BillingMethodStatus } from "@/lib/billing-api";
import { buildLoginHref } from "@/lib/frontend-utils";

export default function BillingMethodsPage() {
  const auth = useAuth();
  if (auth.status === "anonymous") return <AuthRequiredState title="로그인이 필요합니다." message="결제수단을 보려면 로그인해 주세요."><Link className="button button-primary" href={buildLoginHref("/billing-methods")}>로그인</Link></AuthRequiredState>;
  if (auth.status === "error") return <ErrorState title="로그인 상태를 확인할 수 없습니다." message={auth.errorMessage ?? "다시 시도해 주세요."} onRetry={() => void auth.refresh()} />;
  if (auth.status !== "authenticated" || auth.memberId === null) return <LoadingState>결제수단 정보를 불러오고 있습니다.</LoadingState>;
  return <BillingMethodForMember key={auth.memberId} />;
}

function BillingMethodForMember() {
  const auth = useAuth();
  const { markAnonymous } = auth;
  const [status, setStatus] = useState<BillingMethodStatus | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [prepared, setPrepared] = useState(false);
  const [busy, setBusy] = useState(false);
  const activeRef = useRef(false);
  const requestRef = useRef(0);

  const load = useCallback(() => {
    const request = ++requestRef.current;
    void billingApi.method().then((result) => {
      if (!activeRef.current || request !== requestRef.current) return;
      setStatus(result);
      setError(null);
    }).catch((reason: unknown) => {
      if (!activeRef.current || request !== requestRef.current) return;
      if (reason instanceof ApiError && reason.code === "AUTH_REQUIRED") {
        markAnonymous();
        return;
      }
      setStatus(null);
      setError(reason instanceof ApiError ? reason.message : "결제수단 정보를 불러오지 못했습니다.");
    });
  }, [markAnonymous]);

  useEffect(() => {
    activeRef.current = true;
    const timer = window.setTimeout(load, 0);
    return () => { activeRef.current = false; requestRef.current += 1; window.clearTimeout(timer); };
  }, [load]);

  async function prepare() {
    if (busy || !status?.configured) return;
    const request = ++requestRef.current;
    setBusy(true);
    try {
      await auth.executeWithCsrf((csrf) => billingApi.prepare(csrf));
      if (activeRef.current && request === requestRef.current) setPrepared(true);
    } catch (reason) {
      if (activeRef.current && request === requestRef.current) setError(reason instanceof ApiError ? reason.message : "등록 준비를 시작하지 못했습니다.");
    } finally {
      if (activeRef.current && request === requestRef.current) setBusy(false);
    }
  }

  if (status === null && !error) return <LoadingState>결제수단 정보를 불러오고 있습니다.</LoadingState>;
  if (status === null) return <ErrorState title="결제수단 정보를 불러오지 못했습니다." message={error ?? "다시 시도해 주세요."} onRetry={load} />;
  return <section>
    <header className="page-heading">
      <p className="eyebrow">결제수단</p>
      <h1>결제수단 상태</h1>
    </header>
    <section className="section-card">
      <dl className="billing-status-card">
        <div className="status-tile">
          <dt>등록 상태</dt><dd>{status.registered ? "등록된 결제수단이 있어요." : "등록된 결제수단이 없어요."}</dd>
        </div>
        <div className="status-tile">
          <dt>서비스 상태</dt><dd>{status.configured
            ? prepared ? "등록 준비가 완료됐어요." : "결제수단 등록을 준비할 수 있어요."
            : "현재 결제수단을 등록할 수 없어요."}</dd>
        </div>
      </dl>
      {error ? <p className="field-error" role="alert">{error}</p> : null}
      {status.configured ? <button className="button button-primary" type="button" disabled={busy || prepared} onClick={() => void prepare()}>
        {busy ? "준비 중" : "결제수단 등록 준비"}
      </button> : null}
      {prepared ? <p className="field-help" role="status">현재 결제수단 등록을 완료할 수 없습니다.</p> : null}
    </section>
  </section>;
}
