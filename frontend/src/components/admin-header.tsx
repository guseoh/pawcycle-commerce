"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";

const ADMIN_LINKS = [
  ["/admin/operations", "운영 작업"],
  ["/admin/commerce", "커머스 관리"],
  ["/admin/catalog", "카탈로그"],
  ["/admin/engagement", "리뷰·문의"],
] as const;

/** Lightweight admin shell header without customer storefront search or cart/wishlist fetches. */
export function AdminHeaderShell() {
  const pathname = usePathname();
  return (
    <header className="admin-header-shell">
      <div className="admin-header-inner">
        <Link className="admin-header-brand" href="/admin/operations">
          <span>PawCycle</span>
          <span className="admin-header-badge">Admin</span>
        </Link>
        <nav className="admin-header-nav" aria-label="관리자 메뉴">
          {ADMIN_LINKS.map(([href, label]) => (
            <Link key={href} href={href} aria-current={pathname.startsWith(href) ? "page" : undefined}>
              {label}
            </Link>
          ))}
        </nav>
        <Link className="admin-header-storefront" href="/products">
          스토어프론트 보기 →
        </Link>
      </div>
    </header>
  );
}
