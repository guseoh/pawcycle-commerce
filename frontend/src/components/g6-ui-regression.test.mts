import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";

const source = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8");
const accountCss = source("../app/account-visual-v2.css");

test("G6 fixture stays loopback-only and fails closed for unconfigured API requests", () => {
  const fixture = source("../../scripts/visual-fixture.mjs");
  assert.match(fixture, /server\.listen\(3006,'127\.0\.0\.1'/);
  const apiStart = fixture.indexOf("if(path.startsWith('/api/'))");
  const failClosed = fixture.indexOf("return json({code:'QA_ENDPOINT_NOT_CONFIGURED'");
  const proxyStart = fixture.indexOf("const proxy=http.request");
  assert.ok(apiStart >= 0 && failClosed >= 0 && proxyStart >= 0);
  assert.ok(apiStart < failClosed && failClosed < proxyStart);
  assert.match(fixture, /QA_MUTATION_BLOCKED/);
  assert.match(fixture, /for\(const key of \['name','breed','weightKg'\]\)/);
});

test("G6-07: wishlist actions remain identifiable and empty notifications offer no write action", () => {
  const wishlist = source("../app/wishlist/page.tsx");
  const my = source("../app/my/page.tsx");
  const notifications = source("./notification-screen.tsx");
  assert.match(wishlist, /aria-label=\{`\$\{item\.productName\} 상품 보기`\}>상품 보기<\/Link>/);
  assert.doesNotMatch(wishlist + my, /위시리스트|위시에서 제거/);
  assert.match(wishlist, /찜한 상품은 로그인한 계정/);
  assert.doesNotMatch(wishlist, /찜한 상품(?:는|를)/);
  assert.match(wishlist, /undoTimerRef/);
  assert.match(wishlist, /onClick=\{\(\) => void undo\(\)\}/);
  assert.match(notifications, /items\.length > 0 \? <button[^>]*onClick=\{\(\) => void readAll\(\)\}/);
  assert.match(notifications, /disabled=\{pending !== null \|\| unreadCount === 0\}/);
  assert.match(notifications, /notificationApi\.markRead\(id, csrf\)/);
});

test("G6-06: cart and Checkout display server line amounts and keep explicit quantity application", () => {
  const cart = source("../app/cart/page.tsx");
  const checkout = source("../app/checkout/page.tsx");
  assert.match(cart, /className="cart-line-amount"/);
  assert.match(checkout, /className="checkout-line-amount"/);
  for (const page of [cart, checkout]) {
    assert.match(page, /formatPrice\(item\.lineAmount\)/);
    assert.match(page, /formatPrice\(item\.unitPrice \?\? item\.price\)/);
  }
  assert.match(cart, /onChange=\{\(nextValue\) => updateDraft\(item\.skuId, nextValue, item\.availableQuantity\)\}/);
  assert.match(cart, /onClick=\{\(\) => void applyQuantity\(item\)\}/);
  assert.equal((cart.match(/cartApi\.update\(/g) ?? []).length, 1);
});

test("G6-05: order actions follow status and keep the server action boundary", () => {
  const order = source("./commerce-order-detail.tsx");
  assert.ok(order.indexOf('className="section-card order-actions"') > order.indexOf('className="section-card order-overview"'));
  assert.ok(order.indexOf('className="section-card order-actions"') < order.indexOf('aria-labelledby="order-items-title"'));
  assert.match(order, /availableActions\.includes\("REQUEST_CANCELLATION"\)/);
  assert.match(order, /availableActions\.includes\("REQUEST_RETURN"\)/);
  assert.match(order, /onClick=\{\(\) => void quickReorder\(\)\}/);
  assert.equal((order.match(/onClick=\{\(\) => openRequest\(/g) ?? []).length, 2);
});

test("G6-04: plan names and selection state identify the explicit selection", () => {
  const start = source("./subscription-start.tsx");
  assert.doesNotMatch(start, /상세 선택/);
  assert.match(start, /aria-label=\{`\$\{selectedPlan\?\.planVersionId === plan\.planVersionId \? "선택됨" : "이 플랜 선택"\} \$\{plan\.planName\}`\}/);
  assert.match(start, /aria-pressed=\{selectedPlan\?\.planVersionId === plan\.planVersionId\}/);
  assert.match(start, /onClick=\{\(\) => void selectPlan\(plan\)\}/);
});

test("G6-04: current, next and pending facts stay separate without inferred dates", () => {
  const detail = source("./subscription-detail.tsx");
  const comparison = detail.slice(detail.indexOf('<section className="subscription-state-comparison"'), detail.indexOf('<div className="subscription-main">'));
  assert.ok(comparison.indexOf("subscription.currentSnapshot") < comparison.indexOf("subscription.nextDelivery"));
  assert.ok(comparison.indexOf("subscription.nextDelivery") < comparison.indexOf("subscription.pendingChange"));
  assert.match(comparison, /formatIsoLocalDate\(subscription\.pendingChange\.appliesOn\)/);
  assert.match(comparison, /예정된 다음 주문 회차가 없습니다/);
  assert.match(comparison, /적용 예정인 변경이 없습니다/);
  assert.match(detail, /hasAction\("RESCHEDULE_NEXT"\)/);
  assert.match(detail, /command\(subscription\.subscriptionId, command, body, csrf, etag, commandKey\.key\)/);
});

test("G6-03: anonymous notices stay neutral while failures remain alerts", () => {
  const states = source("./async-state.tsx");
  const neutral = states.slice(states.indexOf("export function AuthRequiredState"), states.indexOf("export function ErrorState"));
  assert.doesNotMatch(neutral, /role="alert"|state-panel-error/);
  assert.match(states.slice(states.indexOf("export function ErrorState")), /role="alert"/);
  for (const file of ["../app/my/page.tsx", "../app/checkout/page.tsx", "../app/cart/page.tsx", "../app/addresses/page.tsx", "./pet-profile-screen.tsx"]) {
    const page = source(file);
    assert.match(page, /auth\.status === "anonymous"\) return <AuthRequiredState/);
    assert.match(page, /auth\.status === "error"\) return <ErrorState/);
    assert.match(page, /build(?:Address)?LoginHref\(/);
  }
});

test("G6-03: Checkout explains distinct blockers beside the unchanged explicit action", () => {
  const checkout = source("../app/checkout/page.tsx");
  assert.match(checkout, /const checkoutBlockReason = !cart\.length/);
  assert.match(checkout, /: !addressId \? "주문할 배송지를 선택해 주세요\."/);
  assert.match(checkout, /aria-describedby=\{checkoutBlockReason \? "checkout-block-reason" : undefined\}/);
  assert.match(checkout, /disabled=\{!coupons \|\| !cart\.length \|\| !addressId \|\| unavailable\.length > 0 \|\| busy\}/);
  assert.equal((checkout.match(/checkoutApi\.create\(/g) ?? []).length, 1);
});

test("배송지 미등록 상태와 쿠폰 선택 상태를 주문 요약에서 구분한다", () => {
  const checkout = source("../app/checkout/page.tsx");
  assert.match(checkout, /!addresses\.length \? "주문하려면 배송지를 추가해 주세요\."/);
  assert.doesNotMatch(source("../app/addresses/page.tsx"), /첫 배송지 추가/);
  assert.match(checkout, /href="#checkout-coupons".*couponStatus/);
  assert.match(checkout, /couponError \? "조회 실패" : selectedCoupon\?\.name/);
  assert.match(checkout, /id="checkout-coupons" tabIndex=\{-1\}/);
});

test("상품 설명이 비었을 때 문의 경로를 제공하고 정책별 확인 항목은 한 번만 안내한다", () => {
  const detail = source("./product-detail-screen.tsx");
  assert.doesNotMatch(detail, /아래 상세 설명 확인/);
  assert.match(detail, /href="#product-questions-title">상품 문의로 이동/);
  const policy = source("./trust-pages.tsx");
  assert.equal(policy.match(/정보 미제공/g)?.length, 1);
  assert.match(policy, /className="policy-availability"[\s\S]*?href="\/support"/);
});

test("G6-02: subscription and billing facts preserve server values and pagination", () => {
  const list = source("./subscription-list.tsx");
  const billing = source("../app/billing-methods/page.tsx");
  assert.match(list, /<dl className="subscription-row-fact"><dt>다음 주문 예정일<\/dt><dd>/);
  assert.match(list, /subscription\.nextScheduledDate \? formatIsoLocalDate\(subscription\.nextScheduledDate\) : "예정 없음"/);
  assert.match(list, /\(page \+ 1\) \* result\.size >= result\.totalElements/);
  assert.match(billing, /<dt>등록 상태<\/dt><dd>\{status\.registered/);
  assert.match(billing, /<dt>서비스 상태<\/dt><dd>\{status\.configured/);
  assert.match(billing, /\{status\.configured \? <button[^>]*disabled=\{busy \|\| prepared\}/);
  assert.equal((billing.match(/현재 결제수단을 등록할 수 없어요\./g) ?? []).length, 1);
  assert.doesNotMatch(billing, /billing-unavailable|필요한 경우 등록을 시작할 수 있어요/);
  assert.match(accountCss, /\.subscription-row-fact\s*\{[^}]*gap:6px/);
});

test("G6-01: address actions remain outside the scrolling fields and failures stay in the dialog", () => {
  const address = source("../app/addresses/page.tsx");
  const body = address.indexOf('className="address-dialog-body form-section"');
  const actions = address.indexOf('className="button-row address-dialog-actions"');
  assert.ok(body > 0 && actions > body);
  assert.match(address.slice(body, actions), /error.*role="alert"/);
  assert.match(address.slice(body, actions), /disabled=\{busy\} required=\{required\}/);
  assert.match(accountCss, /\.address-dialog-body\s*\{[^}]*min-height:0;[^}]*overflow-y:auto/);
  assert.match(accountCss, /\.address-dialog-actions\s*\{[^}]*flex:none/);
  assert.match(address, /onCancel=.*closeForm\(\)/);
  assert.match(address, /formOpener\.current\?\.focus\(\)/);
  assert.match(address, /event\.shiftKey && document\.activeElement === first/);
  assert.match(address, /!event\.shiftKey && document\.activeElement === last/);
  assert.match(address, /if \(formOpen && error\) saveErrorRef\.current\?\.focus\(\)/);
});

test("G6-01: pet edit focus enters the input and returns only on explicit completion", () => {
  const pet = source("./pet-profile-screen.tsx");
  assert.match(pet, /if \(editing\) editNameRef\.current\?\.focus\(\)/);
  assert.match(pet, /restoreEditFocus\.current = petId/);
  assert.match(pet, /node && restoreEditFocus\.current === pet\.petId/);
  assert.match(pet, /onCancel=\{\(\) => finishEdit\(pet\.petId\)\}/);
  assert.equal((pet.match(/finishEdit\(pet\.petId\)/g) ?? []).length, 3);
  assert.match(pet, /subscriptionApi\.pets\.patch\(pet\.petId, changes, csrf\)/);
});

test("G6 fixture keeps editable pet names canonical under long-text QA", () => {
  const fixture = source("../../scripts/visual-fixture.mjs");
  assert.match(fixture, /if\(path===\x27\/api\/pets\x27\)return json\(page\(pets\),200,\{raw:true\}\)/);
  assert.match(fixture, /return json\(pet,200,\{raw:true\}\)/);
});

test("G6 authentication expiry is announced only after an authenticated pet request fails", () => {
  const authState = source("./async-state.tsx");
  const petScreen = source("./pet-profile-screen.tsx");
  assert.match(authState, /role=\{announce \? "alert" : undefined\}/);
  assert.match(petScreen, /announce=\{authExpired\}/);
  assert.match(petScreen, /setAuthExpired\(true\); auth\.markAnonymous\(\)/);
});

test("checkout keeps the cancellation outcome after URL cleanup and announces coupon removal in the summary", () => {
  const fail = source("../app/checkout/fail/page.tsx");
  assert.match(fail, /useState\(\(\) => \{[^}]*USER_CANCEL[^}]*PAY_PROCESS_CANCELED/);
  assert.match(fail, /window\.history\.replaceState/);
  assert.match(fail, /cancelled \? "결제를 취소했습니다\." : "결제가 승인되지 않았습니다\."/);
  const checkout = source("../app/checkout/page.tsx");
  assert.match(checkout, /<aside className="checkout-summary"[^]*checkout-coupon-notice" role="status"[^]*<PriceSummary/);
  assert.match(checkout, /couponNotice \? "다시 선택"/);
});

test("wishlist undo waits while the pointer or keyboard is inside and focuses the restored item", () => {
  const wishlist = source("../app/wishlist/page.tsx");
  assert.match(wishlist, /undoHovered \|\| undoFocused \|\| busy !== null\) return;/);
  assert.match(wishlist, /onMouseEnter=.*setUndoHovered\(true\)/);
  assert.match(wishlist, /onMouseLeave=.*setUndoHovered\(false\)/);
  assert.match(wishlist, /onFocus=.*setUndoFocused\(true\)/);
  assert.match(wishlist, /!event.currentTarget.contains\(event.relatedTarget\)/);
  assert.match(wishlist, /focusItem\(item.productId\)/);
});
