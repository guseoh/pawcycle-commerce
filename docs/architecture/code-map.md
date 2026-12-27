# 코드 맵

이 문서는 **어떤 코드가 어디에 있고, 무엇이 무엇에 의존하는지**를 보여 준다. 기능을 고치기 전에 시작 위치를 찾고, 구조를 바꾸기 전에 영향 범위를 확인하는 용도다.

- 확인 기준: `main` `cf50168f`에 8절의 완료 항목을 적용한 상태, 2026-12-27
- 측정 방법: Java·TypeScript 소스의 import와 정규화된 클래스 이름을 정적으로 분석했다. Querydsl `Q타입`은 원본 Entity로 바꿔 셌다. SQL 문자열 안의 테이블 참조는 의존 수에 넣지 않고 4절에 따로 적었다. 런타임 호출량이나 성능은 측정하지 않았다.
- 책임과 규칙의 원본은 [시스템 개요](system-overview.md)와 [Backend Architecture V2](backend-architecture-v2.md)다. 이 문서와 코드가 다르면 코드가 맞다.
- 1~7절은 현재 상태이고, **8절은 완료 항목을 빼면 승인 전 제안**이다.

## 1. 저장소 전체

| 경로 | 내용 | 규모 |
| --- | --- | --- |
| `backend/src/main/java` | Spring Boot 애플리케이션 | Java 689개, 약 38,000줄 |
| `backend/src/main/resources` | 설정, 카탈로그 import JSON, Flyway V1~V29 | 테이블 62개 |
| `backend/src/test/java` | 단위·MySQL 통합·구조 테스트 | Java 269개, 약 47,000줄 |
| `frontend/src/app` | Next.js 경로와 전역 CSS | `page.tsx` 30개, CSS 10개 |
| `frontend/src/components` | 화면·공용 컴포넌트 | 하위 폴더는 `admin-catalog` 하나 |
| `frontend/src/lib` | API 클라이언트, 인증, 화면 로직 | 하위 폴더는 `http` 하나 |
| `infra/local-integration` | 로컬 통합 실행, 관측, 측정용 Compose | |
| `infra/production*` | 운영 이미지·Compose·Nginx·OCI 배포 도구, 관측, 세션 Redis, 지표 proxy | |
| `infra/performance` | k6, 합성 데이터, 규모·격리 측정 | |
| `scripts`, `.github` | CI 분류·검증, Discord 알림, 이미지 배포 | workflow 7개 |
| `qa/MVP4-QA-004` | 최종 제품 로컬 QA 환경 | |
| `docs` | 제품·도메인·API·데이터·ADR·Runbook·보고서 | |

## 2. 요청이 지나가는 길

```text
브라우저
  → Nginx  (/api/ → backend:8080, 그 외 → frontend:3000)
  → frontend/src/app/<경로>/page.tsx
      → components/*-screen.tsx 등
      → lib/*-api.ts → lib/http/client.ts   ← fetch는 이 파일에서만 호출한다
  → common/web/RequestCorrelationFilter → common/security/SecurityConfig
  → <feature>/api/*Controller
  → <feature>/application/*Service          ← 트랜잭션 소유
  → <feature>/persistence/*                 ← JPA, Querydsl, native SQL
  → MySQL
```

엔드포인트에서 처리 메서드를 찾을 때는 [HTTP 엔드포인트 색인](../api/current-endpoints.md)(141개, 테스트가 생성)을 쓴다.

### 계층 규칙

`BackendArchitectureTests`(ArchUnit)가 막는 것:

- `application` → `api`, `infrastructure`, `JdbcTemplate`, `EntityManager`
- `persistence` → `api`, `api` → `persistence`·Entity
- `domain` → `api`, `infrastructure`
- `persistence` 밖에서 Querydsl 사용
- `common` → `member`
- 일반 코드 → `maintenance`, `performance`, `migration`, `bootstrap` (이름을 지정한 5건만 예외)

**막지 않는 것:** feature 사이의 의존 방향과 순환, `persistence` → `application`. 8절의 구조 문제는 대부분 여기서 나온다.

## 3. Backend 모듈

패키지 루트는 `com.pawcycle.backend`다. 줄 수는 `main` 소스 기준이다.

### `catalog` — 210개, 약 12,600줄

| 패키지 | 책임 | 시작점 |
| --- | --- | --- |
| `product` | 상품 목록·검색·상세, AI 상품 비교, 목록 캐시 | `ProductController`, `ProductQueryService`, `ProductDiscoveryQueryRepository` |
| `discovery` | 카테고리·브랜드·필터 탐색 정보 | `CatalogDiscoveryController` |
| `category`, `brand`, `sku` | 기본 Entity와 Repository | `Category`, `Brand`, `Sku` |
| `engagement` | 리뷰, 문의, AI 리뷰 요약 | `ProductEngagementService`, `ReviewSummaryService` |
| `admin` | 관리자 카탈로그. **facet·옵션·이미지 Entity도 여기 있다** | `AdminCatalogController`, `AdminCatalogMutationService`, `AdminCatalogService` |
| `application` | 이름과 달리 카탈로그 대량 import 전용 | `CustomerCatalogImportService` |
| `maintenance` | import CLI와 JDBC 저장 | `ProductionDemoCatalogImportCommand` |

### `commerce` — 하위 모듈 18개

| 패키지 | 책임 | 시작점 | 파일·줄 |
| --- | --- | --- | --- |
| `cart` | 장바구니와 버전 | `CartApplicationService` | 19 · 670 |
| `checkout` | 주문·결제 생성, 결제 대기 만료 | `CheckoutApplicationService`, `CheckoutExpirationTrigger` | 22 · 1,037 |
| `order` | 주문 조회, 빠른 재주문, 주문 Entity | `OrderApplicationService` | 24 · 1,462 |
| `payment` | 일반 결제 승인, 대사, 고립 결제 복구 명령 | `PaymentApplicationService`, `PaymentReconciliationService` | 27 · 2,359 |
| `billing` | 정기결제 수단과 청구 | `BillingApplicationService`, `SubscriptionBillingTrigger` | 22 · 956 |
| `inventory` | 재고 예약·차감·해제와 이동 원장 | `InventoryService` | 11 · 638 |
| `delivery` | 배송 상태 | `DeliveryService` | 10 · 450 |
| `cancellation`, `returning`, `refund` | 취소, 반품, 환불 | `CancellationService`, `ReturnService`, `RefundService` | 25 · 1,400 |
| `coupon`, `membership` | 쿠폰, 등급과 재평가 | `CouponAdminApplicationService`, `MemberCouponQueryService`, `MembershipQueryService`, `MembershipReevaluationService` | 44 · 1,787 |
| `notification`, `wishlist` | 알림, 찜 | `NotificationService`, `WishlistApplicationService` | 18 · 515 |
| `audit`, `operations`, `metrics` | 감사 로그, 운영 조회, 지표 | `AdminAuditService`, `OperationsQueryRepository`, `CommerceMetrics` | 15 · 598 |
| `common` | `CommerceException`과 오류 응답 처리 | `CommerceExceptionHandler` | 3 · 56 |

### 그 외

| 모듈 | 책임 | 시작점 | 파일·줄 |
| --- | --- | --- | --- |
| `subscription` | 펫·플랜, 구독 생성·명령·조회 | `SubscriptionController` → `SubscriptionService`(위임 전용) → `Subscription{Creation,Command,Query}ApplicationService` | 132 · 7,780 |
| `subscription.automation` | 자동 주문, 회차 보정, 알림, 멱등성 정리 | `*Trigger`, `SubscriptionOrderProcessor` | 위에 포함 |
| `recommendation` | 개인화·인기·연관 추천 | `RecommendationService`, `ProductRecommendationService` | 26 · 1,788 |
| `interaction` | 행동 이벤트 수집. `recommendation`이 같은 테이블을 읽는다 | `InteractionService` | 10 · 432 |
| `member` | 로그인, 배송지, 운영 smoke 계정 | `AuthApplicationService`, `MemberAddressApplicationService` | 38 · 1,511 |
| `common` | 오류 응답, 보안, 외부 호출 기록, 스케줄러 실행, 로그, 공용 JDBC 도구(`persistence`) | `SecurityConfig`, `ExternalCallFailures`, `ScheduledJobRunner`, `LegacyTimestampJdbcType` | 24 · 1,220 |
| `foundation` | 로컬·QA 데이터(`bootstrap`). 다른 모듈은 여기에 의존하지 않는다 | `LocalQaBootstrapService` | 8 · 630 |

진입점 `PawcycleBackendApplication`은 웹 서버 외에 카탈로그 import, 고립 결제 복구, smoke 계정 명령도 분기한다.

### 주요 흐름

| 흐름 | 코드 경로 |
| --- | --- |
| 일반 주문 | `CheckoutApplicationService.checkout` → `CartPersistenceAdapter.lockForAdd` → `CheckoutPersistenceAdapter` → `InventoryService.reserve` |
| 결제 승인 | `PaymentApplicationService.confirm` → (트랜잭션 밖) `TossPaymentAdapter` → `applyNormalSuccess` → `OrderPaymentSettlementService` |
| 결제 대사 | `PaymentReconciliationService.reconcile` → (트랜잭션 밖) 결제사 조회 → `complete` |
| 구독 자동 주문 | `SubscriptionOrderAutomationTrigger` → `SubscriptionOrderAutomationService` → `SubscriptionOrderProcessor` → `SubscriptionOrderPersistence` |
| 정기결제 | `SubscriptionBillingTrigger` → `SubscriptionBillingProcessor` → (트랜잭션 밖) `TossBillingAdapter` → `OrderPaymentSettlementService` 또는 `SubscriptionBillingRetryProcessor` |
| 배송지 변경 → 구독 보류 해제 | `MemberAddressApplicationService` → `MemberDefaultAddressChangedEvent` → `SubscriptionAddressEventListener` (같은 트랜잭션) |

상태 값, 잠금, 스케줄러 목록은 [상태 전이](../domain/state-machines.md)가 원본이다.

## 4. Backend 의존 관계

숫자는 의존하는 클래스 쌍의 수다. `common`은 다른 모듈에 의존하지 않는다.

```mermaid
flowchart LR
  subscription -->|21| commerce
  commerce -->|2| subscription
  subscription -->|10| catalog
  subscription -->|4| member
  member -->|1| subscription
  member -->|1| commerce
  commerce -->|24| member
  commerce -->|8| catalog
  catalog -->|5| commerce
  catalog -->|4| member
  recommendation -->|9| catalog
  recommendation -->|5| commerce
  recommendation -->|1| member
  interaction -->|1| member
  foundation -->|15| catalog
  foundation -->|4| member
```

### 순환

`commerce`와 `member.address`를 하위 모듈로 나눠 보면 순환 묶음은 두 개다.

| 순환 묶음 | 순환을 만드는 의존 |
| --- | --- |
| `commerce.billing` · `commerce.payment` · `subscription` · `member.address` | 정기결제 처리기가 `subscription.persistence`를 쓰고, 구독 주문은 `payment`를 쓴다. `billing`과 `payment`는 서로 4건씩 쓴다. 배송지 서비스가 `SubscriptionShippingPersistenceAdapter`를 직접 부른다 |
| 루트 · `catalog` · `commerce.inventory` · `commerce.notification` · `member` | SKU와 재고가 서로 참조한다. 실행 진입점과 maintenance 명령도 서로 참조한다 |

### 다른 모듈의 테이블을 직접 읽거나 쓰는 곳

import에는 나타나지 않는 결합이다. **테이블 구조를 바꿀 때 먼저 확인한다.** 주요 코드만 적었으므로 테이블 이름과 Entity 이름으로 한 번 더 검색한다.

| 코드 | 접근하는 다른 모듈의 테이블 |
| --- | --- |
| `ProductDiscoveryQueryRepository`, `ProductComparisonQueryRepository` | 재고, 리뷰, facet·옵션·이미지 |
| `ProductEngagementPersistence` | 주문, 배송 (구매 확인) |
| `RecommendationJpaQueryRepository` | 카탈로그, 주문, 결제, 재고, 찜 |
| `QuickReorderPersistenceAdapter` | 장바구니, 재고, 상품, 회원 |
| `PaymentReconciliationPersistenceAdapter` | 장바구니, 쿠폰, 주문 |
| `CancellationPersistenceAdapter`, `ReturnPersistenceAdapter`, `RefundPersistenceAdapter` | 주문, 배송, 결제와 서로의 테이블 |
| `BillingPersistenceAdapter`, `NotificationPersistenceAdapter` | 구독 회차 |
| `SubscriptionOrderPersistence`, `SubscriptionBilling*Persistence` | 주문, 결제, 재고, 결제수단, 알림 |
| `RepeatCommerceQueryRepository` | 주문, 결제, 상품, SKU |
| `SubscriptionAggregateWritePersistence`, `SubscriptionDeliveryReminderPersistence` | 알림 (삭제) |
| `OperationsQueryRepository` | 주문, 결제, 배송, 환불, 반품, 구독 |

테이블 전체 목록은 [현재 스키마](../data/current-schema.md)에 있다.

### 영향이 큰 코드

| 대상 | 다른 모듈에서 쓰는 클래스 수 |
| --- | --- |
| `CommerceException` | 32 |
| `AuthenticatedMemberPrincipal` | 27 |
| `ApiErrorResponse` | 13 |
| `AdminAuditService` | 12 |
| `InventoryService`, `LegacyTimestampJdbcType`, `ExternalCallFailures`, `ScheduledJobRunner` | 각 10 |

## 5. Frontend

| 영역 | 파일 | 비고 |
| --- | --- | --- |
| 공통 틀 | `app/layout.tsx` → `lib/auth-context.tsx` → `components/customer-shell.tsx` | `customer-shell`이 경로를 보고 고객·간단·관리자 틀을 고른다 |
| HTTP | `lib/http/client.ts`, `lib/http/api-error.ts`, `lib/csrf-lifecycle.ts` | 모든 요청이 지나간다 |
| 기능별 API | `lib/*-api.ts` | 상품·인증·카테고리는 아직 `lib/api.ts`에 함께 있다 |
| 탐색·상품 | `app/products`, `product-detail-screen`, `product-trust-sections`, `product-purchase-panel`, `catalog-product-card` | |
| 구매 | `app/cart`, `app/checkout`, `toss-payment-widget`, `commerce-order-detail` | |
| 구독 | `subscription-start`, `subscription-detail`, `subscription-list`, `pet-profile-screen` | |
| 관리자 | `admin-catalog/*`, `admin-commerce-screen`, `admin-engagement-screen`, `admin-operations-screen` | |
| 테스트 | `*.test.mts` 32개, `scripts/run-tests.mjs` | Node 내장 테스트 실행기 |

많이 쓰는 파일은 `lib/api.ts`(36곳), `lib/frontend-utils.ts`(30곳), `lib/auth-context.tsx`(27곳), `components/async-state.tsx`(26곳), `lib/http/client.ts`(21곳)다.

### CSS

`app/layout.tsx`가 CSS 9개를 아래 순서로 모든 화면에 불러오고, 관리자 화면은 `admin/admin.css`를 더 불러온다. **뒤의 파일이 앞의 파일을 덮어쓰므로 순서가 곧 동작이다.**

```text
admin/legacy-shell.css → globals.css → shopping.css → visual-closure.css → visual-closure-v2.css
→ admin-operational-v2.css → account-visual-v2.css → visual-closure-v3.css → ui-ux.css
```

클래스 496개 중 313개가 두 개 이상의 파일에 나온다. `admin/legacy-shell.css`(1,122줄)는 이름과 달리 고객 화면에도 적용된다.

## 6. 인프라·CI

| 하려는 일 | 위치 |
| --- | --- |
| 로컬 통합 실행 | `infra/local-integration/compose.yaml`, `smoke.ps1` |
| 로컬 관측·알림 | `infra/local-integration/compose.observability.yaml`, `observability/` |
| 운영 이미지·Compose·Nginx | `infra/production/{backend,frontend}.Dockerfile`, `compose.yaml`, `nginx*.conf` |
| 릴리스·복구 도구 | `infra/production/oci-release.py`, `oci-cd.py`, `trust_transition.py` |
| 운영 관측·세션 저장소 | `infra/production-observability`, `infra/production-session-redis` |
| 성능 측정 | `infra/performance/{k6,scale,synthetic-data,catalog-isolated}` |

| Workflow | 역할 |
| --- | --- |
| `validate-conventions.yml` | 필수 검증. 변경 경로를 분류해 backend·frontend·production·harness를 실행 |
| `validate-pr-metadata.yml` | PR 본문이 수정됐을 때 형식 검증 |
| `isolated-catalog-validation.yml` | 격리 카탈로그 측정 도구 계약 검증 |
| `publish-production-images.yml` | `main` 병합 시 변경 경로에 따라 GHCR 이미지 생성. 한쪽만 바뀌면 그 이미지만 만들고, 문서·테스트만 바뀌면 만들지 않는다. 공통 빌드 파일이나 미분류 경로가 바뀌거나 수동으로 실행하면 둘 다 만든다 |
| `production-release-readiness.yml` | 지정한 SHA의 이미지 준비 확인 |
| `notify-collaboration.yml`, `request-coderabbit-review.yml` | Discord 알림, 리뷰 안내 |

저장소에 배포 파일이 있다는 것이 운영에 적용됐다는 뜻은 아니다. 실제 상태는 [운영 개요](production-operations-overview.md)를 본다.

## 7. 변경 유형별 시작 위치

| 바꾸려는 것 | 먼저 볼 코드 | 함께 확인할 것 |
| --- | --- | --- |
| 상품 검색·정렬·필터 | `ProductDiscoveryQueryRepository` | `ProductListCache`, `lib/catalog-filters.ts` |
| 관리자 카탈로그 항목 | `AdminCatalogController` | `AdminCatalogMutationService`(감사 로그), 목록 캐시 무효화 |
| 결제 성공 후 처리 | `OrderPaymentSettlementService` | 일반 결제, 대사, 정기결제 **세 경로 모두** |
| 재고 규칙 | `InventoryService` | checkout, payment, billing, cancellation, returning. `SubscriptionOrderPersistence`는 재고 테이블을 직접 다룬다 |
| 구독 명령 | `SubscriptionCommandApplicationService` | 멱등성 재응답, 버전, 회차 잠금 |
| 스케줄러 | `*Trigger` | `ScheduledJob`, `SchedulerNames`, 상태 전이 문서 6절 |
| 공개·인증 경로 | `SecurityConfig` | `docs/api/current-endpoints.md`, `nginx.https.conf` 요청 제한 |
| 테이블 | 새 Flyway migration | 4절의 직접 접근 목록, [현재 스키마](../data/current-schema.md) |
| 화면 스타일 | 해당 화면과 `ui-ux.css` | 5절의 CSS 순서, CSS 원문을 읽는 회귀 테스트 3개 |

## 8. 리팩토링 후보

계층 규칙은 이미 테스트로 지켜지고 있다. 남은 문제는 **모듈 사이의 방향, 잘못된 위치, 화면 코드의 밀집**이다. 완료하지 않은 후보의 순환 해소 여부는 4절의 의존 그래프에 이동을 가상으로 적용해 확인했을 뿐, 컴파일하거나 테스트하지는 않았다.

### 완료

| # | 내용 | 결과 |
| --- | --- | --- |
| 2 | 참조가 없던 관리자 헤더, `ProductListReader`와 전용 Snapshot 4개, 전용 Repository 조회 2개 제거 | 동작 변경 없음 |
| 3 | 공용 JDBC 도구 2개를 `foundation.persistence`에서 `common.persistence`로 이동 | `foundation`이 순환에서 빠졌다 |
| 4 | 쿠폰·멤버십 조회를 `MemberCouponQueryService`, `MembershipQueryService`로 분리 | `coupon`·`membership` 순환이 없어졌다 |

### 먼저 할 것

| # | 후보 | 근거 | 효과 | 위험 |
| --- | --- | --- | --- | --- |
| 1 | `OrderPaymentSettlementService`를 Bean으로 주입 | 호출하는 세 곳이 모두 `new`로 만든다. Spring proxy를 거치지 않아 클래스에 선언한 `@Transactional(MANDATORY)`가 **적용되지 않는다**. 지금은 세 곳 모두 트랜잭션 안에서 부르므로 확인된 오동작은 없다 | 선언한 안전장치가 실제로 동작 | 중간. 결제 경로라 결제 회귀 테스트 필요 |
| 5 | 구독 배송지 변경을 `subscription`으로 이동 | 경로도 `/api/subscriptions/{id}/shipping-address`다. 반대 방향은 이미 이벤트로 분리돼 있다 | `member.address`가 순환에서 빠짐 | 낮음~중간. 오류 응답 형식 보존 필요 |

### 그다음

| # | 후보 | 근거 | 주의할 점 |
| --- | --- | --- | --- |
| 6 | `SubscriptionBilling{,Retry}Persistence`를 `commerce.billing.persistence`로 이동 | 각각 `commerce.billing`의 처리기 한 곳에서만 쓴다. 5번과 함께 하면 `subscription`이 순환에서 빠진다 | SQL과 잠금 순서를 그대로 옮기고 MySQL 잠금 회귀를 실행 |
| 7 | `catalog.application`을 `catalog.maintenance`로 이동 | 10개 파일이 모두 import 전용이고, 쓰는 곳도 maintenance와 bootstrap뿐이다 | 구조 테스트의 허용 목록 3건을 함께 갱신 |
| 8 | 관리자 카탈로그를 자원별로 분리 | Controller 한 개에 엔드포인트 45개가 있다. `AdminCatalogMutationService`(482줄)는 감사 로그를 붙이는 위임이 대부분이다 | 감사 로그와 변경을 같은 트랜잭션에 유지. 카테고리 잠금 순서 보존 |
| 9 | facet·옵션·이미지 Entity를 `catalog.admin` 밖으로 이동 | 공개 탐색, 상품 비교, 추천이 관리자 패키지에 의존한다 | Entity 이동이라 Querydsl import 변경이 넓다 |
| 10 | `components`를 기능별 폴더로 나누고 `lib/api.ts`, `lib/frontend-utils.ts`를 분리 | 컴포넌트 34개가 한 폴더에 있다. `frontend-utils`에는 로그인 복귀, 표시 형식, 최근 본 상품, 입력 검증이 섞여 있다 | 파일을 경로로 읽는 회귀 테스트를 함께 수정 |
| 11 | 한 줄에 몰린 JSX 정리 | `admin-catalog/assignments.tsx`에 2,433자 줄이 있고, 화면 파일 16개가 200자 넘는 줄을 8개 이상 갖고 있다 | 동작 변경과 섞지 않는다. 자동 정리 도구 추가는 dependency 승인 필요 |
| 12 | CSS를 화면 단위로 합치기 | 5절 | **가장 위험하다.** 순서가 동작이라 화면별 전후 비교가 필요하다. 한 번에 합치지 않는다 |

### 지금은 건드리지 않을 것

| 대상 | 이유 |
| --- | --- |
| 결제 완료 처리 전체 통합 | [BACKEND-505 T3](../reports/BACKEND-505/T3-payment.md)에서 기각했다. 경로마다 처리 순서와 부수 효과가 다르다. 1번은 이미 공유하는 부분의 연결 방식만 바꾼다 |
| 구독 명령 처리기를 명령별 클래스로 분리, `SubscriptionAggregatePersistence` 교체 | [BACKEND-505 T5](../reports/BACKEND-505/T5-evaluation.md)에서 보류했다. 그 뒤 달라진 근거가 없다 |
| 영속성 Adapter 21개의 병합·분할 | [Backend Architecture V2](backend-architecture-v2.md) R2-06에서 유지로 결정했다 |
| `billing` ↔ `payment` 순환 | 대사가 정기결제 실패 처리를 부르고, 정기결제가 대사를 부른다. 끊으려면 책임을 다시 나눠야 하므로 6번 이후에 판단한다 |
| `catalog` ↔ `inventory` 순환 | `InventoryEntity`가 `Sku`를 JPA 관계로 참조한다. 위치 이동만으로 풀리지 않는다 |
| 카탈로그 import 저장 클래스(925줄, 733줄) | 격리된 운영 도구이고 전용 구조 테스트로 보호된다 |

### 진행 원칙

1. 한 PR에는 이동만 하거나 동작 변경만 한다.
2. API 응답, DB schema, 잠금 순서, 트랜잭션 경계, 멱등성 결과를 바꾸지 않는다.
3. 5·6번으로 순환을 더 줄인 뒤 "모듈 순환 금지"를 `BackendArchitectureTests`에 추가하고, 남은 순환은 예외 목록으로 고정한다.

## 9. 이 문서의 갱신

모듈을 추가·이동하거나 의존 방향을 바꾸는 PR에서 해당 절과 확인 기준 SHA를 함께 고친다. 파일 수와 줄 수는 규모를 보여 주는 값이므로 작은 변경마다 고치지 않는다.
