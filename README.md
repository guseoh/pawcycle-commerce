# 🐾 PawCycle Commerce

반려동물 사료와 소모품을 한 번 구매하거나 정기배송으로 받아볼 수 있는 쇼핑몰입니다. 정기배송을 신청한 뒤에는 다음 회차를 건너뛰거나 배송일을 바꿀 수 있습니다.

[서비스 둘러보기](#서비스-둘러보기) · [로컬에서 실행하기](#로컬에서-실행하기) · [개발 기록](#개발-기록)

## 서비스 둘러보기

- **상품 탐색** · 반려동물 종류, 카테고리, 브랜드로 상품을 찾고 여러 상품을 비교할 수 있습니다.
- **일반 구매** · 장바구니에 상품을 담아 결제하고 주문·배송 상태를 확인할 수 있습니다.
- **정기배송** · 반려동물과 배송 주기를 선택해 구독하고, 다음 배송일을 바꾸거나 이번 회차를 건너뛸 수 있습니다.

[전체 제공 기능](docs/product/current-scope.md)

## 기술 스택

![Java 25](https://img.shields.io/badge/Java%2025-24292F?style=flat-square&logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-24292F?style=flat-square&logo=springboot&logoColor=6DB33F)
![Next.js](https://img.shields.io/badge/Next.js-24292F?style=flat-square&logo=nextdotjs&logoColor=white)
![TypeScript](https://img.shields.io/badge/TypeScript-24292F?style=flat-square&logo=typescript&logoColor=8AC0FF)
![MySQL](https://img.shields.io/badge/MySQL-24292F?style=flat-square&logo=mysql&logoColor=white)
![Redis](https://img.shields.io/badge/Redis-24292F?style=flat-square&logo=redis&logoColor=FF7470)
![Docker](https://img.shields.io/badge/Docker-24292F?style=flat-square&logo=docker&logoColor=67BFFF)

## 애플리케이션 구성

브라우저는 Nginx를 거쳐 Next.js 화면과 Spring Boot API에 같은 주소로 접근합니다. API는 주문과 구독 데이터를 MySQL에 저장하고, Redis를 상품 목록 캐시와 로그인 세션에 사용합니다. 결제 승인·조회·취소와 정기결제는 Toss Payments와 연동합니다.

[시스템 구성 자세히 보기](docs/architecture/system-overview.md)

## 로컬에서 실행하기

Docker Compose v2가 필요합니다. 저장소 루트에서 로컬 설정 파일을 복사한 뒤 예제의 자리 표시자를 로컬 개발용 값으로 채웁니다.

```powershell
Set-Location infra/local-integration
Copy-Item .env.example .env.local
```

```powershell
docker compose --env-file .env.local up --build --detach
docker compose --env-file .env.local ps
```

서비스가 준비되면 [상품 목록](http://localhost:8080/products)을 엽니다. 로그인과 구독에 사용할 데모 계정 및 더 풍부한 상품 데이터 설정은 아래 문서에서 확인할 수 있습니다.

[로컬 실행 가이드](docs/runbook/FOUNDATION-004-local-integration.md) · [데모 상품 데이터로 둘러보기](docs/runbook/MVP4-QA-002-customer-product-experience-local-qa.md)

## 개발 기록

설계 과정과 PR별 변경 내용은 [PawCycle 학습 노트](https://github.com/guseoh/cs/tree/main/Project/pawCycle/PR%ED%95%99%EC%8A%B5%EB%85%B8%ED%8A%B8)에 정리했습니다.

향후 배포는 AWS에서 진행할 예정입니다. [운영 이력과 검증 범위](docs/architecture/production-operations-overview.md)
