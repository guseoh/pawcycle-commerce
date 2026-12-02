# 🐾 PawCycle Commerce

반려동물 사료와 소모품을 한 번 구매하거나 정기배송으로 받아볼 수 있는 쇼핑몰입니다.

## 정기배송은 이렇게 이용해요

사료가 아직 남았다면 이번 배송을 건너뛸 수 있습니다. PawCycle에서는 반려동물에 맞춰 배송 주기를 정하고, 신청 후에도 다음 일정을 바꿀 수 있습니다.

## 대표 설계 결정

| 주제 | 선택 | 실험 결과 |
| --- | --- | --- |
| 구독 목록 조회 | 연관 데이터를 페이지 단위로 일괄 조회 | 100건 기준 질의 **411 → 19회**, 응답시간 중앙값 **202 → 50ms** |
| 상품 목록 캐시 | 반복 조회 경로에 Redis 적용 | 합성 부하 **250 RPS**, p95 **4.71ms** |
| 정기배송 주문 생성 | 배치 크기·주기 조정, 큐 도입 보류 | **1만 건 생성**, 실패 0건, 완료 시간 **12분 24초 추정** |

### 구독 목록에서 반복 조회 제거

![페이지 크기별 관측 질의 수 중앙값. 10건은 51회에서 15회, 20건은 91회에서 15회, 100건은 411회에서 19회로 감소.](docs/assets/portfolio/subscription-query-count.png)

| 페이지 크기 | 관측 질의 수 중앙값 전 → 후 | 응답시간 중앙값 전 → 후 |
| ---: | ---: | ---: |
| 10건 | 51 → 15 | 44 → 21ms |
| 20건 | 91 → 15 | 84 → 19ms |
| 100건 | 411 → 19 | 202 → 50ms |

- **선택** · 반려동물·스냅샷·구성품·다음 일정을 종류별로 조회하고 구독 ID로 묶습니다.
- **비용** · DB 왕복이 줄고 응답 조립에 메모리를 사용합니다. 한 페이지는 최대 100건입니다.
- **측정** · 동일한 구독 100건으로 3회 예열 후 조건별 9회 측정했습니다. 질의 수에는 헬스체크도 포함될 수 있습니다.

[측정 원자료](docs/performance/OPS-PERF-001-local-query-measurement.md) · [목록 조립 코드](backend/src/main/java/com/pawcycle/backend/subscription/application/SubscriptionQueryApplicationService.java)

### 상품 목록에 Redis를 선택한 이유

- **병목** · 반복 조회마다 DB 연결을 빌리고 응답을 다시 조립했습니다. 커넥션 풀을 확대한 실험에서는 지연이 악화됐습니다.
- **선택** · 반복되는 목록 응답을 캐시했습니다. 현재 검색·필터·페이지 조회는 DB에서 직접 처리합니다.

![캐시 적용 전후 p95는 6,854.56ms에서 4.71ms로, p99는 8,590.75ms에서 26.99ms로 감소했습니다.](docs/assets/portfolio/catalog-cache-latency.png)

- **부하 실험** · 캐시 적용 후 목표 250 RPS를 처리했습니다. 시작하지 못한 반복 요청은 5,808건에서 0건, 커넥션 대기 수 최댓값은 116에서 0으로 줄었습니다.
- **정합성** · 상품 변경이 커밋되면 캐시를 지우고 세대 번호를 올립니다. 이전 세대에서 시작한 조회는 결과를 캐시에 다시 쓸 수 없습니다.
- **장애 비용** · Redis 읽기가 실패하면 DB에서 조회합니다. 이때 반복 조회 부하도 DB로 돌아옵니다.

[부하 실험](docs/reports/PERF-PH10-008/PERF-PH10-008-phase10-conclusion.md) · [캐시 설계 결정](docs/adr/ARCH-014-product-list-redis-cache.md) · [조건부 저장 코드](backend/src/main/java/com/pawcycle/backend/catalog/product/application/ProductListCache.java)

### 정기배송 주문 1만 건에서 큐를 보류한 이유

![배치 크기와 실행 간격 조정 전후의 실측 처리 시간과 배치 대기. 대기를 포함한 완료 추정은 107분 15초에서 12분 24초로 줄었습니다.](docs/assets/portfolio/subscription-batch-time.png)

- **병목** · 순수 처리 시간은 495.2초에서 458.7초로 줄었습니다. 전체 완료 시간의 차이는 주로 배치 사이 대기에서 생겼습니다.
- **결정** · 조정 후 20개 배치가 주문 1만 건을 생성했습니다. 실측 458.7초에 대기 19회 × 15초를 더하면 실험 목표인 15분 이내입니다.
- **재검토 조건** · 재시작 후 대기 작업을 보존하거나 소비자를 독립적으로 확장해야 할 때 큐를 다시 검토합니다.

[주문 생성 코드](backend/src/main/java/com/pawcycle/backend/subscription/automation/SubscriptionOrderProcessor.java) · [실험 설정과 기준 측정의 지표 대조 오류](docs/reports/PERF-PH10-008/PERF-PH10-008-phase10-conclusion.md)

## OCI 아키텍처와 운영

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/assets/portfolio/oci-dark.png">
  <img src="docs/assets/portfolio/oci.png" alt="OCI 단일 호스트의 Nginx, Next.js, Spring Boot와 관측 스택. 주문·구독 데이터는 별도 Managed MySQL에 저장합니다.">
</picture>

Nginx는 화면 요청을 Next.js로, API 요청을 Spring Boot로 보냅니다. 관측 경로에서는 Prometheus가 내부 프록시를 통해 백엔드 지표를 가져옵니다.

- **배포** · Nginx·Next.js·Spring Boot를 한 호스트에 수동 배포합니다. Managed MySQL은 별도로 관리합니다.
- **관측** · 1 OCPU·6GB 호스트에서 Prometheus와 Grafana를 별도 Compose로 운영합니다. 호스트 장애 시 서비스와 관측이 함께 영향을 받습니다.
- **OCI 점검** · 상품 화면·API 응답과 지표 수집을 확인했습니다. 위 성능 수치는 격리된 합성 실험 결과입니다.
- **향후 AWS 재배포** · 다중 인스턴스의 스케줄 중복 실행, 호스트 장애 전환, DB 복구가 남은 검증 항목입니다.

[OCI 운영 이력](docs/architecture/production-operations-overview.md) · [관측 설계 결정](docs/adr/ARCH-012-production-observability-boundary.md)

## 백엔드 설계

- **구독 변경** · 컨트롤러는 HTTP 응답, 서비스는 트랜잭션과 상태 변경, 저장 계층은 SQL과 행 잠금을 담당합니다.
- **중복 요청** · 같은 일시정지 요청이 동시에 들어와도 상태는 한 번만 바뀝니다. 나머지 요청에는 기존 결과를 반환합니다. [동시 요청 테스트](backend/src/test/java/com/pawcycle/backend/subscription/SubscriptionIdempotencyConcurrencyIntegrationTests.java)
- **실패 격리** · 회차 보정은 구독마다 독립 트랜잭션을 엽니다. 한 구독에서 오류가 나도 다음 구독을 처리합니다. [보정 통합 테스트](backend/src/test/java/com/pawcycle/backend/subscription/SubscriptionReconciliationIntegrationTests.java)
- **확장 한계** · 보정할 활성 구독 ID를 한 번에 읽습니다. 구독 수가 늘 때 확인할 지표는 보정 한 주기의 실행 시간과 메모리입니다. [보정 코드](backend/src/main/java/com/pawcycle/backend/subscription/application/SubscriptionReconciliationApplicationService.java)

## 기술 스택

![Java 25](https://img.shields.io/badge/Java%2025-24292F?style=flat-square&logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-24292F?style=flat-square&logo=springboot&logoColor=6DB33F)
![Next.js](https://img.shields.io/badge/Next.js-24292F?style=flat-square&logo=nextdotjs&logoColor=white)
![TypeScript](https://img.shields.io/badge/TypeScript-24292F?style=flat-square&logo=typescript&logoColor=8AC0FF)
![MySQL](https://img.shields.io/badge/MySQL-24292F?style=flat-square&logo=mysql&logoColor=white)
![Redis](https://img.shields.io/badge/Redis-24292F?style=flat-square&logo=redis&logoColor=FF7470)
![Docker](https://img.shields.io/badge/Docker-24292F?style=flat-square&logo=docker&logoColor=67BFFF)
