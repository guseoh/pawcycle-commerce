"use client";

import Link from "next/link";
import { useSearchParams } from "next/navigation";
import { Suspense, useEffect, useState } from "react";
import { LoadingState } from "@/components/async-state";

function FailContent() {
  const params = useSearchParams();
  // Keep only the outcome when the callback parameters are removed.
  const [cancelled] = useState(() => {
    const code = params.get("code");
    return code === "USER_CANCEL" || code === "PAY_PROCESS_CANCELED";
  });
  useEffect(() => { window.history.replaceState({}, "", "/checkout/fail"); }, []);
  return <section className="section-card payment-result">
    <p className="eyebrow">{cancelled ? "결제 취소" : "결제 실패"}</p>
    <h1>{cancelled ? "결제를 취소했습니다." : "결제가 승인되지 않았습니다."}</h1>
    <p>{cancelled ? "다시 결제하려면 주문 정보를 확인해 주세요." : "주문은 결제 완료로 처리되지 않았습니다. 결제 수단을 확인한 뒤 다시 시도해 주세요."}</p>
    <div className="button-row">
      <Link className="button button-primary" href="/checkout">주문 정보 다시 확인</Link>
      <Link className="button button-secondary" href="/orders">주문 내역</Link>
    </div>
  </section>;
}

export default function CheckoutFailPage() {
  return <Suspense fallback={<LoadingState>결제 결과를 불러오고 있습니다.</LoadingState>}><FailContent /></Suspense>;
}
