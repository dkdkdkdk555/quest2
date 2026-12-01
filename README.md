# 알림 발송 서버 — 핵심부 구현

발송 요청을 받아 외부 업체(SMS)로 보내고, 실패하면 재시도하며, 같은 요청이 여러 번 와도 한 번만 보내는 서버입니다.
서버 2대가 같은 DB를 큐로 쓰면서 **유실 없음·중복 없음**을 지키는 것이 목표입니다.

| 핵심 기능 | 구현 |
|---|---|
| 발송 요청 접수·상태 조회 API | `POST /notifications`, `GET /notifications/{id}` |
| 상태 전이와 재시도 | PENDING → PROCESSING → SENT / FAILED / UNKNOWN, 지수 백오프 최대 5회 |
| 중복 요청 방지 | `(X-Client-Id, Idempotency-Key)` UNIQUE + `INSERT ... ON CONFLICT DO NOTHING` |
| 가짜 외부 업체 | 같은 애플리케이션을 `fake-vendor` 프로필로 띄운 SMS 업체. 실패율·지연·타임아웃을 실행 중 변경 |

기준 문서: [`PRD.md`](PRD.md), [`db_schema.sql`](db_schema.sql)

---

## 1. 실행

```bash
docker compose up --build
```

| 서비스 | 포트 | 설명 |
|---|---|---|
| `postgres` | 5432 | PostgreSQL 16 (계정·DB 모두 `notification`, 로컬 전용) |
| `app1` | 8080 | 알림 서버 (`SERVER_ID=app1`) |
| `app2` | 8081 | 알림 서버 (`SERVER_ID=app2`) |
| `fake-vendor` | 9090 | 가짜 SMS 업체 (같은 이미지, `fake-vendor` 프로필) |

스키마는 알림 서버가 기동할 때 Flyway(`V1__init.sql` = `db_schema.sql`)로 만듭니다.

### 테스트

```bash
./gradlew test
```

Java 21과 Docker가 필요합니다 (Testcontainers로 PostgreSQL 16을 띄웁니다).

---

## 2. 구성

### 처리 흐름

```
호출 서비스 ──POST──▶ 접수 API ──INSERT ON CONFLICT DO NOTHING──▶ notification (접수 기록 = 발송 대기열)
                                                                     ▲
SMS 디스패처 (서버마다 1개, 1초 주기)                                    │
  ├─ ① 집기: 빈 발송 스레드 수만큼 FOR UPDATE SKIP LOCKED ──────────────┘
  │         PROCESSING + lock_token 발급 + 리스 60초
  └─ 발송 스레드 풀 (대기열 없음, 22개)
       └─ 발송 워커 (알림 1건 = 스레드 1개)
            ②-b 소유권 확인·리스 연장·attempt_count+1·시도 기록   ← 트랜잭션 1
            업체 호출 (트랜잭션 밖, 연결 2초·응답 20초)
            응답 분류
            ③ 결과 기록 (lock_token 조건)                          ← 트랜잭션 2

정리 작업 (30초, ShedLock으로 한 대만): 리스가 끝난 PROCESSING 회수
  열린 시도가 있음(호출 중 다운) → UNKNOWN / 없음(호출 전 다운) → PENDING
```

- **유실 없음**: 접수와 큐 적재가 INSERT 한 번이라 `202` 응답 뒤에는 서버가 죽어도 알림이 남습니다. 처리 중 죽으면 리스가 끝난 뒤 정리 작업이 회수합니다.
- **중복 없음**: 같은 요청은 UNIQUE 제약이 막고, 같은 알림을 두 서버가 집는 것은 `SKIP LOCKED`가 막습니다. 소유권을 잃은 스레드는 `lock_token` 조건 때문에 상태를 덮어쓰지 못합니다.
- **결과를 모를 때는 다시 보내지 않음**: 응답 타임아웃·호출 중 다운은 `UNKNOWN`으로 두고 운영자가 확인합니다 (중복 발송보다 확인 요청이 낫다).

### 응답 분류 (PRD 6.4)

| 업체 응답 | 시도 결과 | 다음 상태 |
|---|---|---|
| 2xx | `SUCCESS` | `SENT` |
| 504를 뺀 5xx, 429, 408, 연결 타임아웃, 연결 거부 | `RETRYABLE_ERROR` | 5회 미만이면 `PENDING`(백오프 30초 → 1분 → 2분 → 4분, ±20%), 5회째 `FAILED` |
| 401·403 | `AUTH_ERROR` | `PENDING` + 시도 횟수 되돌림 + 채널 중지 |
| 그 밖의 4xx | `INVALID_REQUEST` | `FAILED` |
| 응답 타임아웃, 504, 요청 후 연결 끊김, 판정 불가 | `RESPONSE_TIMEOUT` | `UNKNOWN` (자동 재발송 안 함) |

### 패키지

```
src/main/java/com/example/notification
  api/         접수·조회 컨트롤러, DTO, 오류 응답
  intake/      접수 서비스 (멱등)
  dispatch/    디스패처, 발송 워커, 결과 기록(트랜잭션), 재시도 정책
  vendor/      업체 클라이언트 인터페이스, SMS 클라이언트, 응답 분류기
  cleanup/     정리 작업, ShedLock 설정
  fakevendor/  가짜 업체 (fake-vendor 프로필 전용)
  mapper/      MyBatis 매퍼 (SQL은 resources/mapper/*.xml)
  domain/      채널·상태·시도 결과 enum
```

---

## 3. API

공통: JSON, 시각은 ISO-8601 오프셋 포함(`+09:00`), 오류는 `{ "code": "...", "message": "..." }`.

### `POST /notifications` — 발송 요청 접수

| 헤더 | 필수 | 설명 |
|---|---|---|
| `X-Client-Id` | O | 호출 서비스 ID (1~50자) |
| `Idempotency-Key` | O | 멱등키 (1~200자). 예: `order-12345:shipped:sms` |

```json
{ "channel": "SMS", "recipient": "01012345678", "title": null,
  "body": "주문하신 상품이 발송되었습니다.", "scheduledAt": "2026-12-02T09:00:00+09:00" }
```

| 경우 | 응답 |
|---|---|
| 새로 접수 | `202` `{ "id": 1, "status": "PENDING", "duplicate": false }` |
| 같은 `(X-Client-Id, Idempotency-Key)` 재요청 | `202` `{ "id": 1, "status": "<현재 상태>", "duplicate": true }` |
| 헤더 누락 | `400 MISSING_HEADER` |
| 헤더·필드 형식 오류, 알 수 없는 channel | `400 INVALID_REQUEST` |
| `EMAIL`·`PUSH` | `400 UNSUPPORTED_CHANNEL` |

`scheduledAt`이 없거나 과거면 즉시 발송, 미래면 그 시각에 발송합니다 (별도 스케줄러 없이 `next_attempt_at = scheduledAt`).

### `GET /notifications/{id}` — 상태와 시도 이력

`X-Client-Id` 필수. 접수한 호출 서비스만 조회할 수 있고, 다르거나 없는 id면 `404 NOT_FOUND`.

```json
{ "id": 1, "channel": "SMS", "recipient": "01012345678", "status": "SENT", "attemptCount": 2,
  "scheduledAt": null, "nextAttemptAt": "...", "createdAt": "...",
  "attempts": [
    { "attemptNo": 1, "startedAt": "...", "finishedAt": "...", "result": "RETRYABLE_ERROR", "errorCode": "503" },
    { "attemptNo": 2, "startedAt": "...", "finishedAt": "...", "result": "SUCCESS", "errorCode": null } ] }
```

### 가짜 업체 (`fake-vendor`, 9090)

| API | 설명 |
|---|---|
| `POST /fake-sms/send` `{ "to", "text" }` | 성공 시 `200 { "messageId" }` |
| `GET /fake-sms/config` | 현재 동작 설정 |
| `PUT /fake-sms/config` | 동작 설정 교체 (빠진 필드는 기본값, `forcedStatus`를 빼면 해제) |
| `GET /fake-sms/stats` | 실제 발송(2xx 응답) 수: `{ "total", "byRecipient": { "010...": 1 } }` |

| 설정 | 기본값 | 동작 |
|---|---|---|
| `failureRate` | 0.2 | 이 확률로 503 |
| `slowRate` | 0.1 | 이 확률로 `slowDelayMs` 지연 후 200 |
| `slowDelayMs` | 5000 | 지연 시간 (응답 타임아웃 20초보다 짧음) |
| `timeoutRate` | 0.02 | 이 확률로 25초 지연 후 200 (응답 타임아웃 초과 → UNKNOWN) |
| `forcedStatus` | 없음 | 값이 있으면 모든 요청에 그 상태 코드 |

---

## 4. 시연 순서

`docker compose up --build`로 띄운 뒤 다른 터미널에서 실행합니다. 편의를 위해 함수 두 개를 정의합니다.

```bash
send() {  # send <port> <멱등키> <수신자>
  curl -s -X POST "localhost:$1/notifications" -H 'Content-Type: application/json' \
    -H 'X-Client-Id: order-service' -H "Idempotency-Key: $2" \
    -d "{\"channel\":\"SMS\",\"recipient\":\"$3\",\"body\":\"주문하신 상품이 발송되었습니다.\"}"; echo
}
get() {   # get <id>
  curl -s "localhost:8080/notifications/$1" -H 'X-Client-Id: order-service'; echo
}
```

### 1) 접수와 중복 요청

```bash
# app1(8080)으로 30건을 동시에 접수
seq -w 1 30 | xargs -P 10 -I{} curl -s -o /dev/null -X POST localhost:8080/notifications \
  -H 'Content-Type: application/json' -H 'X-Client-Id: order-service' -H 'Idempotency-Key: order-{}:shipped:sms' \
  -d '{"channel":"SMS","recipient":"010123400{}","body":"주문하신 상품이 발송되었습니다."}'

# app2(8081)로 같은 멱등키 재요청 → 같은 id, duplicate=true, 현재 상태
send 8081 order-01:shipped:sms 01012340001
# {"id":<app1이 받은 것과 같은 id>,"status":"<현재 상태>","duplicate":true}
```

어느 서버로 불러도 `(X-Client-Id, Idempotency-Key)` UNIQUE 제약이 한 건만 남깁니다. 충돌한 INSERT도 시퀀스 값은 쓰므로 id는 건너뛸 수 있습니다.

### 2) 상태와 시도 이력 조회

가짜 업체가 기본 20% 확률로 503을 주므로, 30초(±20%) 뒤 재시도된 건이 생깁니다.

```bash
docker compose exec postgres psql -U notification -c \
  "SELECT id, status, attempt_count FROM notification WHERE attempt_count >= 2 ORDER BY id"
get <위에서 나온 id>
# "status": "SENT", "attemptCount": 2,
# "attempts": [ { "attemptNo": 1, "result": "RETRYABLE_ERROR", "errorCode": "503" },
#               { "attemptNo": 2, "result": "SUCCESS",         "errorCode": null } ]
```

### 3) 두 서버 분담

```bash
docker compose logs app1 app2 | grep 집기
# app1-1  | ... [serverId=app1] SMS 집기 N건 ids=[...]
# app2-1  | ... [serverId=app2] SMS 집기 M건 ids=[...]
```

각 서버는 빈 발송 스레드 수(최대 22)만큼 집으므로, 한꺼번에 많이 들어오면 두 서버가 나눠 집습니다.
결과 기록 로그(`[serverId=app2] id=.. attemptNo=.. result=.. → SENT`)에서도 처리한 서버를 볼 수 있습니다.

### 4) 업체가 계속 500 → 재시도 후 FAILED

```bash
curl -s -X PUT localhost:9090/fake-sms/config -H 'Content-Type: application/json' -d '{"forcedStatus":500}'
send 8080 fail-1:sms 01099990001          # 나온 id를 기억
```

백오프가 30초 → 1분 → 2분 → 4분(각 ±20%)이라 **약 7~8분 뒤** `FAILED`가 됩니다.

```bash
get <id>
# "status": "FAILED", "attemptCount": 5, attempts 1~5 모두 RETRYABLE_ERROR / 500

curl -s -X PUT localhost:9090/fake-sms/config -H 'Content-Type: application/json' -d '{}'   # 기본값으로 복구
```

### 5) 응답 타임아웃 → UNKNOWN

```bash
curl -s -X PUT localhost:9090/fake-sms/config -H 'Content-Type: application/json' -d '{"timeoutRate":1}'
send 8080 timeout-1:sms 01088880001
# 응답 타임아웃(20초) 뒤
get <id>
# "status": "UNKNOWN", attempts: [ { "result": "RESPONSE_TIMEOUT", "errorCode": "READ_TIMEOUT" } ]

curl -s -X PUT localhost:9090/fake-sms/config -H 'Content-Type: application/json' -d '{}'   # 복구
```

업체는 25초 뒤 200을 주므로 실제로는 발송됐을 수 있습니다. 그래서 자동 재발송하지 않고 `UNKNOWN`으로 남겨 운영자가 확인하게 합니다.
설정을 바꿔 둔 동안에는 재시도 대기 중이던 다른 알림도 같은 영향을 받습니다.

종료 처리(PRD 6.6)도 여기서 볼 수 있습니다. 호출이 진행 중일 때 `docker compose stop app1`을 하면 더 집지 않고, 진행 중 호출이 응답 타임아웃으로 끝나 `UNKNOWN`이 기록될 때까지(약 20초) 기다린 뒤 내려갑니다.

### 6) 가짜 업체가 받은 발송 확인

```bash
curl -s localhost:9090/fake-sms/stats
# {"total":...,"byRecipient":{"01012340001":1,"01012340002":1, ...}}
```

`stats`는 업체가 2xx로 응답한 요청(= 실제 발송)만 셉니다. 503 뒤 재시도로 성공한 수신자도 1입니다. **수신자별로 1번씩만 발송**되었음을 확인합니다.

### 7) 운영자 SQL

UNKNOWN 재발송 (5단계의 알림, 업체 쪽 확인을 마쳤다고 가정):

```bash
docker compose exec postgres psql -U notification -c \
  "UPDATE notification SET status='PENDING', next_attempt_at=now(), attempt_count=0 WHERE id=<id> AND status IN ('UNKNOWN','FAILED')"
get <id>
# "status": "SENT", attempts: [ 1: RESPONSE_TIMEOUT, 2: SUCCESS ]  — attempt_no는 이어서 증가
```

채널 중지와 해제 (업체 401):

```bash
curl -s -X PUT localhost:9090/fake-sms/config -H 'Content-Type: application/json' -d '{"forcedStatus":401}'
send 8080 auth-1:sms 01077770001
docker compose exec postgres psql -U notification -c "SELECT * FROM channel_control"
# SMS | t | AUTH_ERROR 401 | ...      → 이후 SMS 알림은 집지 않고 PENDING으로 기다린다
get <id>
# "status": "PENDING", "attemptCount": 0  (업체 인증 문제라 시도 횟수에서 뺌)

curl -s -X PUT localhost:9090/fake-sms/config -H 'Content-Type: application/json' -d '{}'   # 업체 정상화
docker compose exec postgres psql -U notification -c "UPDATE channel_control SET paused = false WHERE channel = 'SMS'"
get <id>
# "status": "SENT"
```

---

## 5. 운영자 SQL

운영자 API는 범위 밖이라 같은 동작을 SQL로 합니다.

```bash
docker compose exec postgres psql -U notification
```

```sql
-- 확인이 필요한 알림 (결과를 모름 → 업체 쪽 발송 여부를 확인한 뒤 처리)
SELECT id, recipient, created_at FROM notification WHERE status = 'UNKNOWN' ORDER BY created_at;

-- UNKNOWN·FAILED 재발송: 시도 횟수를 0으로 되돌려 다시 5회의 기회를 준다 (attempt_no는 이어서 증가)
UPDATE notification
   SET status = 'PENDING', next_attempt_at = now(), attempt_count = 0
 WHERE id = :id AND status IN ('UNKNOWN', 'FAILED');

-- 채널 중지 해제 (업체가 401·403을 줘서 자동 중지된 뒤, 인증 정보를 고치고 나서)
UPDATE channel_control SET paused = false WHERE channel = 'SMS';
```

---

## 6. 구현하지 않은 것과 이유

| 항목 | 이유 |
|---|---|
| 이메일·푸시 채널 연동 | 과제에서 1채널만 요구. 채널 구분 구조(채널별 스레드 풀·발송기 인터페이스)는 만들어 두고 SMS만 등록했다 |
| 분당 호출 제한(RateLimiter) | 과제에서 설계 문서만 요구. 설계 6장에 방식 기재. 이번 구현에서 집기 개수는 빈 스레드 수만 쓴다 |
| 서킷 브레이커 | 업체 장애 시 호출을 아끼는 보호 장치이며 유실·중복 방지(정합성)와는 무관하다. 브레이커 없이도 재시도·최대 횟수·UNKNOWN 처리로 상태는 올바르게 끝난다 |
| 운영자 API (재발송, 채널 중지 해제) | 과제 구현 범위 밖. 같은 동작을 하는 SQL을 5장에 적었다 |
| 지표·알람 (Micrometer, Prometheus) | 설계 7장에 기재. 코드는 Actuator health만 둔다 |
| 로드밸런서(Nginx) | 접수 API는 어느 서버로 불러도 같다. 시연은 서버 2대의 포트를 각각 호출한다 |
| 호출 서비스 인증 | 범위 밖. `X-Client-Id` 헤더를 그대로 신뢰한다 |
| 보관 기간·파티셔닝 | 범위 밖 |

---

## 7. 가정과 이번에 정한 값

설계 문서에 없던 값으로, 구현하면서 정했습니다.

| 항목 | 정한 값 |
|---|---|
| 호출 서비스 식별 | `X-Client-Id` 헤더 |
| 중복 접수 응답 | 새 접수와 같은 `202`, 본문에 `duplicate: true` |
| 같은 멱등키·다른 본문 | 본문을 비교하지 않고 기존 건을 돌려준다 |
| 조회 권한 | 접수한 `X-Client-Id`만 조회, 다르면 `404` (존재 여부를 노출하지 않음) |
| 접수 채널 | SMS만. `EMAIL`·`PUSH`는 `400 UNSUPPORTED_CHANNEL`, 알 수 없는 값은 `400 INVALID_REQUEST` |
| 응답 시각 | `+09:00`(Asia/Seoul) 오프셋으로 직렬화 |
| lock_token 발급 | 집기 UPDATE에서 행마다 `gen_random_uuid()` |
| 표에 없는 응답 | 504를 뺀 5xx는 재시도. 판정할 수 없는 예외는 `RESPONSE_TIMEOUT`(`IO_ERROR`) → `UNKNOWN` |
| 재시도 지터 | ±20% (여러 건이 같은 순간에 몰려 재시도하지 않게). 지터를 곱한 뒤 상한 5분으로 잘라 대기가 5분을 넘지 않는다 |
| 정리 작업 락 | ShedLock 최대 25초·최소 10초 유지 (30초 주기, DB 시각 기준) |
| 종료 대기 | 진행 중 발송은 응답 타임아웃(20초)까지 대기, Spring 종료 단계 25초, compose `stop_grace_period` 30초 |
| 운영자 재발송 | `attempt_count`를 0으로 되돌림 |
| 가짜 업체 기본 확률 | 실패 20%, 지연 10%(5초), 타임아웃 2%(25초) |
| 가짜 업체 판정 순서 | `forcedStatus` → 난수 한 번으로 타임아웃·실패·지연 구간 → 나머지 200 (확률 합이 1을 넘으면 앞 구간 우선) |
| 가짜 업체 집계 | 2xx로 응답한 요청(= 실제 발송)만 수신자별로 센다 |
| 테스트 업체 | WireMock (응답 순서를 정확히 통제하기 위해) |
| 포트 | app1 8080, app2 8081, fake-vendor 9090 |

---

## 8. 테스트

`./gradlew test` 한 줄로 모두 실행됩니다. 통합 테스트는 Testcontainers PostgreSQL 16 위에서 Flyway로 스키마를 만들고, 업체는 WireMock으로 통제합니다.
테스트 설정: 백오프 0초, 응답 타임아웃 1초, 리스 5초, 집기 주기 200ms.

| # | 테스트 | 클래스 | 증명하는 것 |
|---|---|---|---|
| T1 | 중복 요청 | `IdempotencyConcurrencyTest` | 같은 멱등키로 10개 스레드가 동시에 HTTP 접수 → 알림 1행, id 모두 같음, `duplicate=false`는 1개 |
| T2 | 실패 후 재시도 성공 | `RetryThenSuccessTest` | 503 → 503 → 200 → `SENT`, `attempt_count = 3`, 이력 `RETRYABLE_ERROR ×2, SUCCESS` |
| T3 | 최대 재시도 초과 | `MaxAttemptsExceededTest` | 항상 503 → `FAILED`, 시도 5건, 업체 요청 정확히 5번 |
| T4 | 동시 처리 | `ConcurrentDispatchTest` | 300건을 서버 ID가 다른 디스패처 2개가 처리 → 모두 `SENT`, 업체 요청 300번, 수신자별 1번, 시도 이력 1건씩, 두 서버 모두 일부 처리 |
| T5 | 응답 타임아웃 | `ResponseTimeoutTest` | 늦은 응답 → `UNKNOWN`, 시도 `RESPONSE_TIMEOUT`, 다시 집히지 않음 |
| T6 | 정리 작업 | `CleanupJobTest` | 리스 만료 PROCESSING: 열린 시도 있음 → `UNKNOWN`+`LEASE_EXPIRED`, 없음 → `PENDING`, 리스 유효 건은 그대로 |
| T7 | 소유권 상실 | `OwnershipLossTest` | 다른 `lock_token`으로 결과 기록 → 0행, 상태 그대로 (시도 이력은 남음) |
| T8 | 401 | `AuthErrorPauseTest` | `PENDING`, `attempt_count` 되돌림, 채널 중지, 집기 제외, 해제 후 `attempt_no` 겹치지 않음 |
| T9 | 응답 분류 | `ResponseClassifierTest` | 6.4 표 전 행, 연결 타임아웃 vs 응답 타임아웃 구분 |
| T10 | 예약 발송 | `ScheduledDispatchTest` | 예약 시각 전에는 집히지 않고 지나면 발송 |

그 밖에: 접수·조회 API 검증(`NotificationApiTest`), 실제 HTTP 클라이언트 예외 분류(`SmsVendorClientTest`), 가짜 업체(`FakeSmsControllerTest`), 재시도 정책(`RetryPolicyTest`), 디스패처 자동 기동·종료 대기(`DispatcherLifecycleTest`, `DispatcherShutdownTest`), ShedLock 락(`CleanupScheduleTest`).
