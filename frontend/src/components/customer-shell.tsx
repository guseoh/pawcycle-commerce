"use client";

import Link from "next/link";
import { createReturnDrafts } from "@/lib/return-drafts";
import { useAuth } from "@/lib/auth-context";
import { createContext, useContext, useEffect, useState } from "react";
import { usePathname } from "next/navigation";
import { AppHeaderShell } from "./app-header";
import { AppFooter } from "./app-footer";
import { AdminHeaderShell } from "./admin-header";
import { LegacyAdminFooter } from "./legacy-admin-footer";
import { OrbitMark } from "./orbit-mark";

const accountLinks = [["/my", "내 정보"], ["/orders", "주문 내역"], ["/subscriptions", "내 정기배송"], ["/wishlist", "찜한 상품"], ["/pets", "반려동물"], ["/addresses", "배송지"], ["/billing-methods", "결제수단"], ["/notifications", "알림"]];

// Keep search terms, account data and record IDs out of browser history titles.
const customerTitles: Record<string, string> = {
  "/": "홈", "/products": "상품 목록", "/compare": "상품 비교", "/cart": "장바구니",
  "/checkout": "주문 정보 확인", "/checkout/success": "결제 결과", "/checkout/fail": "결제 취소·실패",
  "/orders": "주문 내역", "/subscriptions": "내 정기배송", "/subscriptions/new": "정기배송 신청",
  "/my": "내 정보", "/wishlist": "찜한 상품", "/addresses": "배송지 관리", "/pets": "반려동물 프로필",
  "/billing-methods": "결제수단 상태", "/notifications": "알림", "/login": "로그인",
  "/support": "고객지원", "/faq": "자주 묻는 질문", "/notice": "공지사항",
  "/shipping": "배송 안내", "/returns": "교환·반품 안내",
};

function pageTitle(pathname: string) {
  const label = customerTitles[pathname]
    ?? (/^\/products\/[^/]+$/.test(pathname) ? "상품 상세"
      : /^\/orders\/[^/]+$/.test(pathname) ? "주문 상세"
      : /^\/subscriptions\/[^/]+$/.test(pathname) ? "정기배송 상세" : null);
  return label ? `${label} | PawCycle` : "PawCycle Commerce";
}

const ReturnContext = createContext<ReturnType<typeof createReturnDrafts> | null>(null);

export function useReturnDrafts() {
  const drafts = useContext(ReturnContext);
  if (!drafts) throw new Error("CustomerShell is required");
  return drafts;
}

export function CustomerShell({ children }: { children: React.ReactNode }) {
  const pathname = usePathname();
  const { memberId } = useAuth();
  const [drafts] = useState(createReturnDrafts);
  useEffect(() => drafts.visit(pathname, memberId), [drafts, pathname, memberId]);
  const [small, setSmall] = useState(false);
  useEffect(() => { const media = window.matchMedia("(max-width: 1023px)"); const update = () => setSmall(media.matches); update(); media.addEventListener("change", update); return () => media.removeEventListener("change", update); }, []);
  const admin = pathname.startsWith("/admin");
  const login = pathname === "/login";
  const compact = login || pathname.startsWith("/checkout") || /^\/(?:subscription\/)?subscriptions\/.+/.test(pathname) || /^\/orders\/.+/.test(pathname);
  const account = accountLinks.some(([href]) => href === pathname);
  return <div className={admin ? "admin-theme" : `customer-theme${login ? " auth-theme" : ""}`}>
    <title>{pageTitle(pathname)}</title>
    <a className="skip-link" href="#main-content">본문으로 건너뛰기</a>
    {admin ? <AdminHeaderShell /> : compact ? <header className="compact-header"><Link className="brand" href="/" aria-label="PawCycle 홈"><OrbitMark /><strong>PawCycle</strong></Link><Link href="/products">상품으로 돌아가기</Link></header> : <AppHeaderShell />}
    <main id="main-content" className={`page-shell${account ? " account-layout" : ""}`}>
      {account ? <details key={String(small)} className="account-navigation" open={!small}><summary onClick={event => { if (!small) event.preventDefault(); }}>내 정보 메뉴</summary><nav aria-label="내 정보">{accountLinks.map(([href, label]) => <Link key={href} href={href} aria-current={pathname === href ? "page" : undefined}>{label}</Link>)}</nav></details> : null}
      <div className="page-content"><ReturnContext.Provider value={drafts}>{children}</ReturnContext.Provider></div>
    </main>
    {admin ? <LegacyAdminFooter /> : <AppFooter compact={login} />}
  </div>;
}
