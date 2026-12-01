# 개발 계획 — 알림 발송 서버 핵심부

> 기준 문서: `PRD.md`, `db_schema.sql` (작성 2026-12-01)
> 진행 상황: `.claude/STATUS.md` · 마일스톤별 작업: `.claude/plan/M0.md` ~ `M5.md`
> 이 계획은 PRD를 **어떤 순서로, 어떤 단위로** 구현할지만 정한다. 구현 범위와 수치는 PRD를 따른다.

---

## 0. 작업 원칙

1. **PRD 2.1만 구현한다.** PRD 2.2 항목은 코드에 넣지 않고 README에 이유만 적는다.
2. **PRD·스키마에 없는 수치·동작은 만들지 않는다.** 필요해지면 작업을 멈추고 §6에 올려 결정을 받은 뒤 진행한다.
3. **스키마는 바꾸지 않는다.** `V1__init.sql`은 `db_schema.sql`과 바이트 단위로 같다 (`cmp`로 확인).
4. **SQL 규칙 (PRD 4장)**
   - 상태 값은 리터럴 (`status = 'PENDING'`), `#{status}` 바인드 금지
   - 시각 계산·비교는 DB `now()`만 사용 (자바 `Instant.now()`로 리스·재시도 시각을 만들지 않음)
   - 소유권이 필요한 UPDATE에는 `lock_token = #{lockToken} AND status = 'PROCESSING'`. 0행이면 그 건의 처리를 즉시 멈춘다
5. **마일스톤은 테스트가 모두 통과한 상태로 끝내고**, 의미 단위로 커밋한다 (§5).
6. 마일스톤을 시작하거나 끝낼 때, 결정이 나거나 막힐 때 `STATUS.md`를 갱신한다.

---

## 1. 범위 가드

### 1.1 구현한다 (PRD 2.1) → 마일스톤

| PRD 항목 | 마일스톤 |
|---|---|
| 접수 API (`POST /notifications`, 멱등키, 즉시·예약 접수) | M1 |
| 조회 API (`GET /notifications/{id}`, 상태 + 시도 이력) | M1 |
| 업체 클라이언트 (연결 2초·응답 20초), 응답 분류 | M2 |
| 가짜 업체 (SMS, 실패율·지연·타임아웃, 실행 중 변경, 수신자별 집계) | M2 |
| 디스패처 (1초 집기, SKIP LOCKED, lock_token, 리스) | M3 |
| 발송 워커 (②-b → 업체 호출(트랜잭션 밖) → ③) | M3 |
| 재시도 (지수 백오프·지터, 최대 5회) | M3 |
| 401·403 채널 중지 (시도 횟수 되돌림, 집기에서 제외) | M3 |
| 예약 발송 (`next_attempt_at = scheduled_at`, 별도 스케줄러 없음) | M1(접수) + M3(집기) |
| 종료 처리 (집기 중단, 진행 중 호출 대기) | M3 |
| 정리 작업 (30초, ShedLock, UNKNOWN/PENDING 회수) | M4 |
| Docker Compose (postgres + app1 + app2 + fake-vendor) | M0(postgres) + M5(완성) |

### 1.2 구현하지 않는다 (PRD 2.2) — 의존성도 추가하지 않는다

| 항목 | 지킬 것 |
|---|---|
| 이메일·푸시 채널 | 채널 구분 구조(채널별 스레드 풀·발송기 인터페이스)만 두고 **SMS만 등록**. EMAIL·PUSH 접수는 `400 UNSUPPORTED_CHANNEL` |
| 분당 호출 제한 | RateLimiter 없음. 집기 개수 = 빈 스레드 수만 |
| 서킷 브레이커 | Resilience4j 등 추가 금지 |
| 운영자 API | 재발송·중지 해제는 README의 SQL로만 |
| 지표·알람 | Micrometer 커스텀 지표·Prometheus 없음. Actuator `health`만 |
| 로드밸런서 | Nginx 없음. 시연은 8080·8081을 각각 호출 |
| 호출 서비스 인증 | `X-Client-Id` 그대로 신뢰 |
| 보관 기간·파티셔닝 | 없음 |
| 그 밖에 PRD에 없는 것 | 목록 조회 API, 가짜 업체 통계 초기화 API, 시연 자동화 스크립트 등 만들지 않음 |

### 1.3 범위 안의 구현 수단 (기능이 아니라 PRD 요구를 지키기 위해 필요한 것)

| 수단 | 왜 필요한가 |
|---|---|
| `notification.dispatch.enabled`, `notification.cleanup.enabled` 설정 | PRD 7: fake-vendor 프로필에서 디스패처·정리 작업을 꺼야 함. 테스트(T4·T6·T7)에서 자동 디스패처를 끄고 직접 제어 |
| Bean Validation (`spring-boot-starter-validation`) | PRD 5.1 필드·헤더 길이 규칙 검증 |
| 발송 풀의 거절 처리 (M3 R1) | Semaphore 반납과 스레드 복귀 사이 경합으로 `RejectedExecutionException`이 나는 것을 막음 |
| 디스패처별 "집은 건수" 카운터 | PRD 9.2 로그 규칙(집은 건수) + T4 "두 서버가 모두 일부를 처리함" 검증. 완료 후 `locked_by`가 지워지므로 DB로는 확인 불가 |
| 정리 작업 SQL에 `RETURNING id` 추가 | PRD 9.2 로그 규칙(알림 id). 동작은 PRD 6.5와 동일 |

---

## 2. 구조

### 2.1 흐름

```
호출 서비스 ──POST/GET──▶ api ──▶ intake ──INSERT ON CONFLICT──▶ notification (접수 기록 = 큐)
                                                                    ▲
ChannelDispatcher(SMS, 서버마다 1개)                                  │
  ├─ n = Semaphore(22) 빈 개수 ── ① 집기 (SKIP LOCKED, lock_token, 리스 60초) ─┘
  └─ 발송 풀 (SynchronousQueue, 최대 22)
       └─ SendWorker (알림 1건 = 스레드 1개)
            ② -b 소유권 확인·리스 연장·attempt_count+1·시도 INSERT   (트랜잭션 1)
            업체 호출 (RestClient, 트랜잭션 밖, 커넥션 미보유)
            응답 분류 (ResponseClassifier)
            ③ 결과 기록 / 401·403 되돌림 + channel_control 중지        (트랜잭션 2)
            finally: Semaphore 반납

CleanupJob (30초, ShedLock, 한 대만) ── 리스 만료 PROCESSING → UNKNOWN(열린 시도 있음) / PENDING(없음)

fake-vendor 프로필: FakeSmsController만 뜬다 (DB·디스패처·정리 작업 없음), 포트 9090
```

### 2.2 패키지 (PRD 10장)

```
src/main/java/com/example/notification     (Q1)
  api/         컨트롤러, 요청·응답 DTO, 예외 처리
  intake/      접수 서비스 (멱등)
  dispatch/    ChannelDispatcher, SendWorker, 결과 기록 트랜잭션 빈, RetryPolicy
  vendor/      VendorClient 인터페이스, SmsVendorClient, ResponseClassifier
  cleanup/     CleanupJob, ShedLock 설정
  fakevendor/  가짜 업체 (fake-vendor 프로필 전용)
  mapper/      MyBatis 매퍼 인터페이스
src/main/resources
  application.yml, application-fake-vendor.yml
  mapper/*.xml
  db/migration/V1__init.sql
```

### 2.3 트랜잭션 경계

| 단계 | 트랜잭션 | SQL 출처 | 메모 |
|---|---|---|---|
| 접수 | 문장별 자동 커밋 | PRD 5.1 | INSERT가 0행이면 기존 건 SELECT |
| ① 집기 | 단독, 바로 커밋 | PRD 6.2 | 디스패처 스레드 |
| ②-b | 단독 (UPDATE + INSERT) | PRD 6.3-1 | UPDATE 0행이면 호출하지 않고 종료 |
| 업체 호출 | **없음** | — | DB 커넥션을 잡지 않음 |
| ③ 결과 기록 | 단독 (시도 UPDATE + 알림 UPDATE) | PRD 6.3-4 | 알림 UPDATE 0행 → 경고 로그, 상태 유지 |
| ③ 401·403 | 단독 (시도 UPDATE + 되돌림 + upsert) | PRD 6.3-5 | |
| 정리 작업 | 단독 (두 문장 순서대로) | PRD 6.5 | |

`@Transactional` 메서드는 워커와 다른 빈에 둔다 (자기 호출이면 프록시가 적용되지 않음).

### 2.4 설정 (`application.yml`, `notification.*`)

| 키 (안) | 운영 값 (PRD 6.1) | 테스트 값 (PRD 8: 짧게) |
|---|---|---|
| `server-id` | `${SERVER_ID}`, 없으면 호스트명 | 테스트마다 지정 |
| `dispatch.enabled` | true | 테스트별로 켜고 끔 |
| `dispatch.poll-interval` | 1s | 200ms |
| `dispatch.lease` | 60s | 5s (응답 타임아웃 1초보다 길게) |
| `dispatch.max-attempts` | 5 | 5 |
| `dispatch.backoff.base` / `max` / `jitter` | 30s / 5m / 0.2 | 0s / 0s / 0 |
| `dispatch.threads.SMS` | 22 | 22 |
| `vendor.sms.base-url` | `http://fake-vendor:9090` (compose) | WireMock 주소 |
| `vendor.sms.connect-timeout` / `read-timeout` | 2s / 20s | 2s / 1s |
| `cleanup.enabled` / `interval` | true / 30s | false (T6은 직접 호출) |

그 밖: `spring.datasource.hikari.maximum-pool-size: 22` (PRD 3장), `spring.lifecycle.timeout-per-shutdown-phase: 25s` (Q7).

---

## 3. 마일스톤

| M | 내용 | 완료 조건 (PRD 11장) | 테스트 | 상세 |
|---|---|---|---|---|
| M0 | 프로젝트 골격: Gradle, Spring Boot 3.x, MyBatis, Flyway(V1), Testcontainers 테스트 베이스, compose(postgres만) | 빈 컨텍스트 테스트 통과, 스키마 생성 확인 | 컨텍스트·스키마 | [M0](plan/M0.md) |
| M1 | 접수·조회 API, 멱등 처리 | T1 통과 | T1 (+API 보조) | [M1](plan/M1.md) |
| M2 | 업체 클라이언트(타임아웃), 응답 분류기, 가짜 업체 | T9 통과, 가짜 업체 단독 실행 확인 | T9 (+클라이언트·가짜 업체 보조) | [M2](plan/M2.md) |
| M3 | 디스패처·발송 워커·재시도·401/403 | T2, T3, T4, T5, T7, T8, T10 통과 | T2·T3·T4·T5·T7·T8·T10 | [M3](plan/M3.md) |
| M4 | 정리 작업 + ShedLock | T6 통과 | T6 | [M4](plan/M4.md) |
| M5 | compose 완성(app1·app2·fake-vendor), README, 시연 순서 검증 | `docker compose up --build`로 9.2 시연이 실제로 됨 | 전체 + 수동 시연 | [M5](plan/M5.md) |

순서: M0 → M1 → M2 → M3 → M4 → M5. M3은 M1(접수)과 M2(업체 클라이언트·분류기)가 모두 필요하다.

---

## 4. 테스트 지도

| # | 테스트 | 종류 | 마일스톤 | 클래스 (안) |
|---|---|---|---|---|
| T1 | 동시 중복 요청 10스레드 | 통합 (HTTP) | M1 | `IdempotencyConcurrencyTest` |
| T2 | 503 → 503 → 200 | 통합 (WireMock) | M3 | `RetryThenSuccessTest` |
| T3 | 항상 503 → FAILED, 요청 5번 | 통합 (WireMock) | M3 | `MaxAttemptsExceededTest` |
| T4 | 300건, 디스패처 2개 | 통합 (WireMock) | M3 | `ConcurrentDispatchTest` |
| T5 | 응답 타임아웃 → UNKNOWN | 통합 (WireMock) | M3 | `ResponseTimeoutTest` |
| T6 | 정리 작업 2분기 | 통합 | M4 | `CleanupJobTest` |
| T7 | 소유권 상실 → 0행 | 통합 | M3 | `OwnershipLossTest` |
| T8 | 401 → 되돌림 + 채널 중지 | 통합 (WireMock) | M3 | `AuthErrorPauseTest` |
| T9 | 응답 분류 (6.4 전 행) | 단위 | M2 | `ResponseClassifierTest` |
| T10 | 예약 발송 | 통합 (WireMock) | M3 | `ScheduledDispatchTest` |

공통: Testcontainers `postgres:16` 컨테이너 하나를 테스트 클래스끼리 공유하고, Flyway로 스키마를 만든다. 테스트마다 `notification_attempt`·`notification`·`channel_control`을 비우고 WireMock을 초기화한다. `./gradlew test`는 Docker가 떠 있어야 한다.

---

## 5. 커밋 전략

- 형식: `<type>(M#): <요약>` — type은 `build`·`feat`·`test`·`docs`·`chore`
- 테스트가 깨진 상태로 커밋하지 않는다. 기능과 그 기능의 테스트는 같은 커밋에 넣어도 된다.
- 마일스톤별 커밋 단위는 각 `plan/M#.md`의 "커밋" 절을 따른다.
- 첫 커밋: `docs: PRD·DB 스키마·개발 계획 추가` (PRD.md, db_schema.sql, .gitignore, .claude/ 계획 문서)

---

## 6. 결정 사항 — PRD·스키마에 없던 값·동작 (2026-12-02 결정)

PRD 원칙("없는 수치·동작을 새로 만들지 않는다. 필요하면 멈추고 보고한다")에 따라 보고하고 결정을 받았다. README "가정과 이번에 정한 값"에도 적는다.
새로 생기면 Q9부터 이어 붙이고, 결정 전에는 그 작업을 멈춘다.

| Q | 항목 | 결정 | 적용 |
|---|---|---|---|
| Q1 | 베이스 패키지·group | `com.example.notification` (group `com.example`) | M0 |
| Q2 | ShedLock 락 유지 시간 | `lockAtMostFor` **25초**, `lockAtLeastFor` **10초** (30초 주기). 정합성은 SQL 조건이 지키므로 락은 낭비 방지용 | M4 |
| Q3 | 가짜 업체 `stats` 집계 기준 | **2xx로 응답한 요청(= 실제 발송)만** 수신자별로 센다. `total`도 같은 기준 | M2 |
| Q4 | 6.4 표에 없는 응답 | **504를 뺀 나머지 5xx → `RETRYABLE_ERROR`**. 1xx·3xx는 따로 다루지 않는다 (분기·테스트 없음). 판정 불가 예외 → `RESPONSE_TIMEOUT`, `error_code` = `IO_ERROR` | M2 |
| Q5 | 알 수 없는 `channel` 값 (`FAX`, 소문자, 누락) | `400 INVALID_REQUEST` | M1 |
| Q6 | 응답 시각의 오프셋 | `Asia/Seoul`(+09:00)로 직렬화 | M1 |
| Q7 | 종료 대기 | compose app1·app2 `stop_grace_period: 30s`, `spring.lifecycle.timeout-per-shutdown-phase: 25s`, 발송 스레드 풀은 종료 시 `awaitTermination`으로 진행 중 작업을 기다림 (응답 타임아웃 20초), Dockerfile `ENTRYPOINT`는 exec 형식 `["java", "-jar", ...]` (PID 1인 java가 SIGTERM을 직접 받게) | M3·M5 |
| Q8 | 운영자 재발송 SQL의 `attempt_count` | 재발송 시 `0`으로 되돌림 (`attempt_no`는 계속 증가) | M5 |

대기 시간 관계: 응답 타임아웃 20초 ≤ 종료 단계 25초 ≤ docker 종료 대기 30초.

---

## 7. 리스크와 대응

| R | 리스크 | 대응 | 마일스톤 |
|---|---|---|---|
| R1 | 워커가 `finally`에서 Semaphore를 반납한 직후, 스레드가 풀로 돌아가기 전에 디스패처가 제출하면 `SynchronousQueue` 풀(최대 22)이 거절함 | 거절 핸들러에서 `queue.put()`으로 짧게 기다려 넘김. Semaphore가 빈 스레드를 보장하므로 곧 받아감. 대기열이 쌓이지 않는다는 PRD 규칙은 유지 | M3 |
| R2 | `HttpConnectTimeoutException`은 `HttpTimeoutException`의 하위 클래스 | 분류기에서 연결 타임아웃을 **먼저** 검사. T9에 순서 회귀 테스트 | M2 |
| R3 | `RETURNING`을 MyBatis `<select>`로 받으면 같은 세션 안에서 1차 캐시가 결과를 재사용할 수 있음 | `RETURNING` 문은 `flushCache="true" useCache="false"` | M1·M3 |
| R4 | null 바인드의 타입 추론 실패 (`#{scheduledAt}`, `#{retryDelaySeconds}`) | `jdbcType` 지정 (`TIMESTAMP_WITH_TIMEZONE`, `INTEGER`) | M1·M3 |
| R5 | `lock_token`(uuid) 매핑 | `java.util.UUID`로 받고, 드라이버 매핑이 안 되면 UUID TypeHandler 추가 | M3 |
| R6 | fake-vendor 프로필에서 DataSource·Flyway·MyBatis 자동 설정이 뜨면 DB 없이 기동 실패 | `application-fake-vendor.yml`에서 자동 설정 제외 + DB 의존 빈은 `@Profile("!fake-vendor")` | M2 |
| R7 | 종료 순서: 워커가 ③을 쓰기 전에 DataSource가 닫힘 | 디스패처를 `SmartLifecycle`로 두어 빈 소멸 전에 집기 중단 → `shutdown()` → `awaitTermination(20초)`. 종료 단계 25초·docker 30초 안에 들어감 (Q7). 못 끝낸 건은 정리 작업이 회수 (PRD 6.6) | M3 |
| R8 | T4 "두 서버가 모두 일부를 처리함"이 한쪽 쏠림으로 흔들림 | WireMock 응답에 작은 고정 지연을 둬 한쪽이 전부 가져가지 못하게 함 (테스트 전용 값) | M3 |
| R9 | 테스트에서 리스가 응답 타임아웃보다 짧으면 정상 호출이 회수됨 | 테스트 리스 5초 > 응답 타임아웃 1초 | M3 |
| R10 | app1·app2가 동시에 Flyway 마이그레이션 | Flyway가 PostgreSQL advisory lock으로 직렬화함. compose 기동에서 확인 | M5 |
| R11 | Flyway 10 이상은 PostgreSQL 지원이 별도 모듈 | `flyway-database-postgresql` 추가 | M0 |
| R12 | ShedLock 7.x는 Spring 7(Boot 4) 대상 | Boot 3.5와 맞는 **ShedLock 6.x**를 쓴다 | M4 |
