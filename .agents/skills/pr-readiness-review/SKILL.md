---
name: pr-readiness-review
description: >-
  PawCycle Commerce의 Pull Request를 병합하기 전에 최신 HEAD, main drift, CI, review와 의미상 위험을 확인해 READY 또는 CHANGES REQUIRED로 판정할 때 사용한다.
---

# PR Readiness Review Skill

이 Skill은 **병합 준비도 검토 절차**만 정의한다. 공통 안전·Git write·운영 경계는 루트 `AGENTS.md`, Harness 완료 기준은 `docs/runbook/lean-harness.md`, GitHub evidence 수집 방법은 `docs/runbook/github-mcp-agent.md`를 따른다.

## 대상 PR 자동 탐색

사용자가 PR 번호를 명시하지 않았더라도 구현 에이전트 작업 직후 `검토해줘`, `이어서 검토`, `최종 검토해줘`처럼 요청하면 PR 번호를 다시 요구하는 것을 기본 동작으로 삼지 않는다.

다음 순서로 관련 open PR을 찾는다.

1. 현재 요청이나 대화에 명시된 PR 번호가 있으면 그것을 사용한다.
2. 현재 작업의 Task ID 또는 branch가 알려져 있으면 정확히 일치하는 open PR을 우선한다.
3. 그렇지 않으면 base가 `main`이고 PR 본문에 `<!-- pawcycle-ai-handoff: review-ready -->`가 있는 최신 open PR을 찾는다.
4. 여러 후보가 있으면 현재 Task ID, branch, 최근 작업 맥락과 head SHA를 이용해 좁힌다.
5. 그래도 동률인 후보가 남으면 임의 선택하지 않고 후보를 명시한다.

handoff marker는 **검토 시작 신호**일 뿐 merge-ready, `Verified` 또는 사용자 승인으로 해석하지 않는다. 이 Skill 활성화나 검토 요청 자체는 쓰기 권한을 부여하지 않는다. 외부 동작은 루트 AGENTS의 승인 경계를 따른다.

## 실행 절차

1. **최신 상태 고정**
   - PR이 open인지, Draft인지, base/head branch와 최신 head SHA를 확인한다.
   - 최신 `main`과 비교해 behind/base drift, conflict, mergeable 상태를 확인한다.
   - 이후 모든 검증과 review evidence가 이 head SHA를 대상으로 하는지 확인한다.

2. **자동 검증 확인**
   - Repository Validation, metadata validation과 작업 위험에 필요한 추가 workflow를 확인한다.
   - aggregate 실패가 있으면 원인 job을 먼저 찾고 `ci-failure-triage` Skill로 넘긴다.
   - 미실행·skipped·cancelled 검증을 success로 취급하지 않는다.

3. **리뷰 확인**
   - CodeRabbit·Codex Review의 자동 실행 조건, manual-review reminder 및 `@coderabbitai review`·`@codex review` 발행 위임 경계는 루트 `AGENTS.md`의 `리뷰` 절을 단일 원본으로 따른다.
   - **CodeRabbit evidence 확인**: 최신 HEAD가 실제 CodeRabbit review `commit_id`에 포함되는지, 또는 신뢰 가능한 CodeRabbit 봇의 완료 요약 coverage가 최신 HEAD를 포함하는지 확인한다. 완료 요약은 review 수행 증거일 뿐 finding 해결·병합 승인이 아니며, reminder comment나 passing status만으로 review 완료를 주장하지 않는다.
   - **Manual review 요청 경계**: 위임이 없으면 임의로 `@coderabbitai review`·`@codex review`를 발행하지 않고 manual review 필요 상태를 보고한다. 위임된 경우(승인된 실행 범위 포함)에는 구현 에이전트를 포함한 에이전트가 user-authenticated GitHub 경로로 최신 HEAD를 재확인한 뒤 HEAD당 한 번 요청할 수 있다. repository automation은 이 명령을 대신 발행하지 않는다.
   - **Codex Review evidence 확인**: `chatgpt-codex-connector` 봇의 review submission과 inline comment를 확인한다. `commit_id`가 최신 HEAD와 다르면 stale로 취급하며, 사용량 제한·설정 꺼짐·리뷰 없음은 `Codex Review 미실행`으로 기록한다.
   - 최신 HEAD에 대한 Codex `P0`·`P1` finding은 수정 확인, 계약·테스트 근거를 남긴 무효 판정, 사용자의 명시적 수용 중 하나로 닫히기 전까지 blocker다. `P2`는 유효하면 수정하거나 후속 작업으로 분리하고 판정 근거를 남긴다.
   - rate limit·파일 수·서비스 제한으로 최신 HEAD review가 없으면 한계를 기록하고 독립 diff 검토와 테스트로 보완한다. 필수 reviewer evidence와 예외 근거는 Lean Harness §12에 따라 확인하며, 근거가 없으면 미충족·Drift를 보고한다.
   - review submission, inline thread, issue comment의 실제 상태를 최신 HEAD와 현재 계약·코드·테스트에 대조해 판정한다.

4. **의미상 diff 검토**
   - 작업 목적과 Acceptance Criteria 대비 실제 변경이 충분한지 본다.
   - 데이터·transaction·보안·release/운영 side effect처럼 CI Green만으로 보장되지 않는 경계를 우선 검토한다.
   - 관련 없는 변경, 숨은 scope expansion, rollback 불가능한 변경이 없는지 확인한다.

5. **Evidence 정합성 확인**
   - PR 본문의 검증 결과, 미실행 항목, review 한계와 남은 위험이 실제 최신 상태와 일치하는지 확인한다.
   - 오래된 run 번호, stale HEAD, 이미 해결된 finding을 현재 evidence처럼 남기지 않는다.

6. **최종 판정**
   - `READY`: blocker 없음 + 필수 검증·요구되는 review evidence(또는 승인 정책에 따른 명시적 예외 근거) 완료 + 남은 위험이 수용 가능하고 명시됨.
   - `CHANGES REQUIRED`: 코드·계약·검증·review blocker 또는 불명확한 안전 경계가 남음.
   - 실제 운영 검증을 수행하지 않았다면 `Production Verified`를 사용하지 않는다.

## 출력

- Latest State
- Blocking Findings
- Validation Evidence
- Review Limitations
- Remaining Risk
- Decision: `READY` 또는 `CHANGES REQUIRED`

## 병합 경계

이 Skill의 기본 산출물은 **판정**이다. 사용자가 해당 PR의 병합까지 명시적으로 위임한 경우에만 루트 `AGENTS.md`의 병합 전 재확인 조건을 적용해 병합 단계로 진행한다.

기술 검증과 사용자 검토 상태를 구분한다. 구현자의 자체 검토를 독립 검토로 표시하지 않는다. 기능 변경은 실제 diff에서 정상·실패 동작과 기대값을 대조하고 미해결 질문을 밝힌다. 상세 기준은 Lean Harness §12를 따른다.
