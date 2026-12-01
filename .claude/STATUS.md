# 진행 상황

- 마지막 갱신: 2026-12-02
- 현재 단계: **전체 완료** (M0~M5)
- 다음 작업: 없음

상태 표기: ⬜ 대기 · 🔄 진행 중 · ✅ 완료 · ⛔ 막힘

---

## 마일스톤

| M | 내용 | 상태 | 완료 조건 | 완료일 | 커밋 |
|---|---|---|---|---|---|
| M0 | 프로젝트 골격 | ✅ | 빈 컨텍스트 테스트 통과, 스키마 생성 확인 | 2026-12-02 | `0029dd8` `64fe5be` `5444cd8` `8fb670f` |
| M1 | 접수·조회 API, 멱등 처리 | ✅ | T1 통과 | 2026-12-02 | `c928550` `2814201` `67d8994` |
| M2 | 업체 클라이언트, 응답 분류기, 가짜 업체 | ✅ | T9 통과, 가짜 업체 단독 실행 확인 | 2026-12-02 | `87e71df` `cb26092` `ecaaa75` |
| M3 | 디스패처·발송 워커·재시도·401/403 | ✅ | T2·T3·T4·T5·T7·T8·T10 통과 | 2026-12-02 | `b0133a3` `8bd5121` `f740889` `a1c876e` `cfdc58f` `a442955` |
| M4 | 정리 작업 + ShedLock | ✅ | T6 통과 | 2026-12-02 | `3bd6ac4` |
| M5 | compose 완성, README, 시연 검증 | ✅ | `docker compose up --build`로 9.2 시연 동작 | 2026-12-02 | `045f9a2` `d1d27dd` |

## 테스트

| # | 테스트 | 마일스톤 | 상태 |
|---|---|---|---|
| T1 | 중복 요청 (10스레드 동시) | M1 | ✅ |
| T2 | 실패 후 재시도 성공 | M3 | ✅ |
| T3 | 최대 재시도 초과 | M3 | ✅ |
| T4 | 동시 처리 (300건, 디스패처 2개) | M3 | ✅ |
| T5 | 응답 타임아웃 → UNKNOWN | M3 | ✅ |
| T6 | 정리 작업 | M4 | ✅ |
| T7 | 소유권 상실 | M3 | ✅ |
| T8 | 401 → 채널 중지 | M3 | ✅ |
| T9 | 응답 분류 단위 테스트 | M2 | ✅ |
| T10 | 예약 발송 | M3 | ✅ |

## 결정 사항 (상세: [PLAN.md §6](PLAN.md))

| Q | 항목 | 필요 시점 | 상태 | 결정 |
|---|---|---|---|---|
| Q1 | 베이스 패키지·group | M0 | 결정 (12-02) | `com.example.notification` |
| Q2 | ShedLock lockAtMostFor·lockAtLeastFor | M4 | 결정 (12-02) | lockAtMostFor 25초, lockAtLeastFor 10초 |
| Q3 | 가짜 업체 stats 집계 기준 | M2 | 결정 (12-02) | 2xx 응답만 집계 |
| Q4 | 6.4 표에 없는 응답 분류 | M2 | 결정 (12-02) | 504 외 5xx → 재시도, 1xx·3xx 다루지 않음, 판정 불가 예외 IO_ERROR |
| Q5 | 알 수 없는 channel 값 | M1 | 결정 (12-02) | `400 INVALID_REQUEST` |
| Q6 | 응답 시각 오프셋 | M1 | 결정 (12-02) | `Asia/Seoul` (+09:00) |
| Q7 | compose 종료 대기 시간 | M5 | 결정 (12-02) | stop_grace_period 30s, timeout-per-shutdown-phase 25s, awaitTermination, ENTRYPOINT exec 형식 |
| Q8 | 운영자 재발송 SQL의 attempt_count | M5 | 결정 (12-02) | `attempt_count = 0`으로 되돌림 |

## 사전 작업

- [x] git 저장소 생성 (`main`)
- [x] `.gitignore` (Java·Gradle·Spring Boot·IDE·OS·`.env`)
- [x] 개발 계획 수립 (`.claude/PLAN.md`, `.claude/plan/M0~M5.md`)
- [x] 첫 커밋 (`docs: PRD·DB 스키마·개발 계획 추가`) — `0029dd8`

## 환경

| 항목 | 값 |
|---|---|
| JDK | OpenJDK 21.0.10 |
| Gradle (로컬) | 8.13 — wrapper 생성용 |
| Docker | 28.0.4 (daemon 27.2.0) — Testcontainers·compose |

## 블로커

없음

## 작업 로그

| 날짜 | 내용 |
|---|---|
| 2026-12-02 | 재시도 백오프 수정: 지터를 곱한 뒤 상한(5분)으로 자르도록 순서 변경(이전에는 상한 뒤 지터라 최대 360초). `RetryPolicyTest` 상한 경계 테스트 추가(이전 구현에서 5건 실패 확인), 전체 테스트 통과 |
| 2026-12-02 | M5 완료: `docker compose up --build`로 4개 서비스 기동, Flyway는 app2만 적용·app1은 up to date(R10). 시연 1~7 실제 실행: 중복 접수 같은 id, 재시도 이력, 두 서버 분담(app1 76·app2 44 / 깨끗한 재기동에서 8·22), forcedStatus=500 → 31·61·125·237초 간격 5회 후 FAILED, timeoutRate=1 → UNKNOWN, stats 수신자 123명 모두 1회, UNKNOWN 재발송 → SENT(attempt_no 2), 401 → 채널 중지·PENDING·attempt_count 0 → 해제 후 SENT. `docker compose stop app1`이 진행 중 호출을 20초 기다려 UNKNOWN 기록 후 종료. `./gradlew test` 77건 통과. 메모: zsh에서는 `$i:s`가 수정자로 해석되어 README 예시는 `${i}`·xargs 사용 |
| 2026-12-02 | M4 완료: `./gradlew test` 전체 통과(T6 + 스케줄·ShedLock 락 10초 유지 확인). 로컬 앱 2대(local1·local2)에서 리스 만료 2건이 26초 만에 회수(열린 시도 → UNKNOWN+LEASE_EXPIRED, 없음 → PENDING), 회수 로그는 한 대에서만. 구현 메모: ShedLock 설정(`ShedLockConfig`)과 스케줄(`CleanupJob`)은 별도 클래스. shedlock.locked_by는 ShedLock 기본값인 호스트명 |
| 2026-12-02 | M3 완료: `./gradlew test` 테스트 클래스 18개 전체 통과(T2·T3·T4·T5·T7·T8·T10 + 재시도 정책·자동 기동·종료 대기). T4·종료 테스트 3회 재실행 통과, T4 분담 154/146. 로컬(postgres+가짜 업체+앱) 10건 → 모두 SENT, 재시도 이력(30초·72초 백오프), stats 수신자별 1. 구현 메모: 테스트는 test 프로필에서 자동 디스패처를 끄고 ChannelDispatcher를 직접 시작·중지(캐시된 컨텍스트 간섭 방지). 401·403 처리·종료 처리 코드는 디스패처 커밋에 함께 들어감 |
| 2026-12-02 | M2 완료: `./gradlew test` 53건 통과(T9 24건, WireMock 클라이언트 5건, 가짜 업체 7건 추가). 가짜 업체 단독 실행(postgres 없음): health UP, 기본 설정 20회 중 503 3회, `forcedStatus=500` 적용, stats는 200만 17건 집계 |
| 2026-12-02 | M1 완료: `./gradlew test` 17건 통과(T1 + API 보조 12건), T1 3회 재실행 모두 통과. 로컬 curl로 접수·중복 접수·조회·다른 client 404 확인. 도메인 enum은 `domain` 패키지에 둠 |
| 2026-12-02 | M0 완료: `./gradlew test` 4건 통과(컨텍스트·V1·테이블 4개·부분 인덱스 3개), compose postgres + `bootRun`으로 Flyway V1 적용·`/actuator/health` UP 확인. `V1__init.sql`과 `db_schema.sql` `cmp` 동일 |
| 2026-12-02 | Q1~Q8 결정 반영. 라이브러리 버전 확인(Boot 3.5.16, MyBatis starter 3.0.5, ShedLock 6.11.0, WireMock 3.13.2, Gradle 8.14.8). M0 착수 |
| 2026-12-01 | git 저장소 생성, `.gitignore` 작성, PRD·스키마 검토 후 개발 계획 수립. PRD에 없는 값 8건(Q1~Q8) 보고 |

---

## 갱신 규칙

- 마일스톤 시작 시 🔄, 완료 조건 확인 후 ✅ + 완료일 + 커밋 해시
- 테스트가 통과하면 해당 행 ✅
- 결정이 나면 "확인 필요" 표의 상태를 `결정`으로 바꾸고 내용을 적는다
- PRD에 없는 값·동작이 새로 필요해지면 작업을 멈추고 PLAN.md §6에 Q를 추가한 뒤 보고한다
- 막히면 해당 마일스톤 ⛔ + 블로커에 사유
- 작업 로그는 하루 한 줄 이상
