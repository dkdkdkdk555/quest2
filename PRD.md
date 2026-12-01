# 알림 발송 서버 — 핵심부 구현 PRD

> 기준 문서: `/db_schema.sql`(테이블·인덱스) 와 본문서(`/PRD.md`)
> 이 PRD는 **제출물 B(코드)**를 만들기 위한 문서다. 설계는 이미 확정됐으므로 여기서는 "무엇을, 어디까지, 어떻게 구현하고 무엇으로 검증하는가"만 정한다.
> 이 문서와 `/db_schema.sql`에 없는 수치·동작을 새로 만들지 않는다. 필요하면 작업을 멈추고 보고한다.

---

## 1. 목표

과제가 요구하는 핵심 4가지와 테스트 4종을 **동작하고, 테스트로 증명되고, 한두 줄 명령으로 시연할 수 있게** 만든다.

1. 발송 요청 접수 API와 상태 조회 API
2. 상태 전이와 재시도 처리
3. 중복 요청 방지
4. 임의로 실패하거나 지연되는 가짜 외부 업체 (SMS 1채널)

성공 기준

- `docker compose up` 한 줄로 PostgreSQL, 알림 서버 2대, 가짜 업체가 뜬다.
- 필수 테스트 4종(중복 요청, 실패 후 재시도 성공, 최대 재시도 초과, 동시 처리)이 `./gradlew test` 한 줄로 통과한다.
- 커밋이 마일스톤·작업 단위로 나뉘어 있다.

판단 기준: **설계의 정합성(유실 없음·중복 없음)을 보여주는 코드만 만든다.** 보호 장치·운영 편의 기능은 설계 문서와 README로 넘긴다.

---

## 2. 범위

### 2.1 구현한다

| 구분 | 내용 |
|---|---|
| 접수 API | `POST /notifications`. 멱등키로 중복 접수 차단, 즉시·예약 발송 모두 접수 |
| 조회 API | `GET /notifications/{id}`. 현재 상태 + 시도 이력 |
| 디스패처 | 1초마다 집기(SKIP LOCKED, lock_token, 리스), 발송 스레드에 분배 |
| 발송 워커 | ②-b 소유권 확인·시도 기록 → 업체 호출(트랜잭션 밖) → ③ 결과 기록 |
| 응답 분류·재시도 | 2xx·5xx·429·408·연결 실패·4xx·401/403·응답 타임아웃 분류, 지수 백오프 재시도, 최대 5회 |
| 401·403 채널 중지 | 시도 횟수 되돌림 + `channel_control` 중지. 집기에서 중지 채널 제외 |
| 정리 작업 | 30초마다 ShedLock으로 한 대만 실행. 리스 만료 건을 UNKNOWN 또는 PENDING으로 회수 |
| 가짜 업체 | SMS 업체 흉내. 실패율·지연·타임아웃을 설정으로 조절, 실행 중 변경 가능 |
| 예약 발송 | 별도 스케줄러 없음. 접수 시 `next_attempt_at = scheduled_at`이면 집기가 그 시각에 집는다 (추가 비용 없이 동작) |
| 실행 환경 | Docker Compose: postgres + 알림 서버 2대 + 가짜 업체 |

### 2.2 구현하지 않는다 (README에 이유와 함께 기재)

| 항목 | 이유 |
|---|---|
| 이메일·푸시 채널 연동 | 과제에서 1채널만 요구. 채널 구분 구조(채널별 스레드 풀·발송기 인터페이스)는 만들어 두고 SMS만 등록한다 |
| 분당 호출 제한(RateLimiter) | 과제에서 설계 문서만 요구. 설계 6장에 방식 기재. 이번 구현에서 집기 개수는 `빈 스레드 수`만 쓴다 |
| 서킷 브레이커 | 업체 장애 시 호출을 아끼는 보호 장치이며, 유실·중복 방지(정합성)와는 무관하다. 브레이커 없이도 재시도·최대 횟수·UNKNOWN 처리로 상태는 올바르게 끝난다 |
| 운영자 API (재발송, 채널 중지 해제) | 과제 구현 범위 밖. README에 같은 동작을 하는 SQL을 적는다 |
| 지표·알람 (Micrometer, Prometheus) | 설계 7장에 기재. 코드는 Actuator health만 둔다 |
| 로드밸런서(Nginx) | 접수 API는 어느 서버로 불러도 같다. 시연은 서버 2대의 포트를 각각 호출한다 |
| 호출 서비스 인증 | 범위 밖. `X-Client-Id` 헤더를 그대로 신뢰한다 |
| 보관 기간·파티셔닝 | 범위 밖 |

---

## 3. 기술 스택

| 항목 | 선택 |
|---|---|
| 언어 | Java 21 |
| 프레임워크 | Spring Boot **3.x** 최신 패치 (과제 조건. 4.x 사용 금지) |
| 빌드 | Gradle |
| 데이터 접근 | MyBatis (mybatis-spring-boot-starter). SQL은 XML 매퍼에 둔다 |
| DB | PostgreSQL 16 |
| 마이그레이션 | Flyway. `V1__init.sql` = `/db_schema.sql` 내용 그대로 |
| 커넥션 풀 | HikariCP, `maximum-pool-size: 22` |
| HTTP 클라이언트 | Spring `RestClient` + `JdkClientHttpRequestFactory` (연결 2초, 응답 20초) |
| 스케줄 락 | ShedLock (JDBC, `usingDbTime()`) |
| 테스트 | JUnit 5, Testcontainers(PostgreSQL 16), WireMock(`wiremock-standalone`, Jetty 충돌 회피), Awaitility |

라이브러리 버전은 서로 호환되는 최신 안정판을 고르고 `build.gradle`에 고정한다.

---

## 4. 데이터

`/db_schema.sql`을 그대로 쓴다. 테이블을 추가하거나 컬럼을 바꾸지 않는다.

| 테이블 | 이번 구현에서 쓰는 곳 |
|---|---|
| `notification` | 접수 INSERT, 조회, 집기, 소유권 확인, 결과 기록, 정리 작업 |
| `notification_attempt` | ②-b 시도 기록 INSERT, ③ 결과 UPDATE, 조회, 정리 작업 판정 |
| `channel_control` | 401·403 시 upsert, 집기에서 중지 채널 제외 |
| `shedlock` | 정리 작업 락 |

SQL 작성 규칙

- 상태 값은 SQL에 **리터럴**로 쓴다 (`status = 'PENDING'`). `#{status}`로 바인드하면 부분 인덱스를 못 쓸 수 있다.
- 시각 계산과 비교는 전부 DB의 `now()`로 한다. 자바에서 `Instant.now()`로 리스·재시도 시각을 만들지 않는다.
- 소유권이 필요한 모든 UPDATE에는 `lock_token = #{lockToken} AND status = 'PROCESSING'` 조건을 건다. 영향받은 행이 0이면 소유권을 잃은 것이므로 그 건의 처리를 즉시 중단한다.

---

## 5. API

공통

- 요청·응답은 JSON. 시각은 ISO-8601 오프셋 포함 (`2026-12-02T09:00:00+09:00`).
- 오류 응답: `{ "code": "...", "message": "..." }`

### 5.1 `POST /notifications` — 발송 요청 접수

| 헤더 | 필수 | 설명 |
|---|---|---|
| `X-Client-Id` | O | 호출 서비스 ID (1~50자). 인증은 범위 밖 |
| `Idempotency-Key` | O | 멱등키 (1~200자). 예: `order-12345:shipped:sms` |

```json
{
  "channel": "SMS",
  "recipient": "01012345678",
  "title": null,
  "body": "주문하신 상품이 발송되었습니다.",
  "scheduledAt": "2026-12-02T09:00:00+09:00"
}
```

| 필드 | 필수 | 규칙 |
|---|---|---|
| `channel` | O | `SMS`만 허용. `EMAIL`·`PUSH`는 `400 UNSUPPORTED_CHANNEL` (이번 구현 미지원) |
| `recipient` | O | 1~512자 |
| `title` | X | 0~200자 |
| `body` | O | 1자 이상 |
| `scheduledAt` | X | 없으면 즉시 발송. 과거 시각이면 즉시 발송과 같다 |

처리

```sql
INSERT INTO notification (client_id, idempotency_key, channel, recipient, title, body,
                          scheduled_at, next_attempt_at)
VALUES (#{clientId}, #{idempotencyKey}, #{channel}, #{recipient}, #{title}, #{body},
        #{scheduledAt}, COALESCE(#{scheduledAt}, now()))
ON CONFLICT (client_id, idempotency_key) DO NOTHING
RETURNING id;
-- 0행이면 기존 건 조회
SELECT id, status FROM notification WHERE client_id = #{clientId} AND idempotency_key = #{idempotencyKey};
```

응답

| 경우 | 상태 코드 | 본문 |
|---|---|---|
| 새로 접수 | `202 Accepted` | `{ "id": 1, "status": "PENDING", "duplicate": false }` |
| 같은 (client_id, 멱등키) 재요청 | `202 Accepted` | `{ "id": 1, "status": "<현재 상태>", "duplicate": true }` |
| 헤더 누락·형식 오류 | `400` | `MISSING_HEADER` / `INVALID_REQUEST` |
| 지원하지 않는 채널 | `400` | `UNSUPPORTED_CHANNEL` |

- 같은 멱등키로 본문이 다른 요청이 와도 기존 건을 돌려준다 (본문 비교는 하지 않는다. README에 가정으로 기재).

### 5.2 `GET /notifications/{id}` — 상태와 시도 이력 조회

| 헤더 | 필수 | 설명 |
|---|---|---|
| `X-Client-Id` | O | 접수한 호출 서비스만 조회 가능. 다르면 `404` (존재 여부를 노출하지 않음) |

```json
{
  "id": 1,
  "channel": "SMS",
  "recipient": "01012345678",
  "status": "SENT",
  "attemptCount": 2,
  "scheduledAt": null,
  "nextAttemptAt": "2026-12-01T22:00:10+09:00",
  "createdAt": "2026-12-01T22:00:00+09:00",
  "attempts": [
    { "attemptNo": 1, "startedAt": "...", "finishedAt": "...", "result": "RETRYABLE_ERROR", "errorCode": "503" },
    { "attemptNo": 2, "startedAt": "...", "finishedAt": "...", "result": "SUCCESS", "errorCode": null }
  ]
}
```

- 없는 id → `404 NOT_FOUND`

---

## 6. 발송 처리

### 6.1 설정값

| 키 | 값 | 출처 |
|---|---|---|
| 서버 ID | 환경변수 `SERVER_ID` (없으면 호스트명) | 구성도 |
| 집기 주기 | 1초. 빈손이면 1초 쉬고, 꽉 채워 집혔으면 바로 다시 집는다 | 설계 1장 |
| 채널별 발송 스레드 | SMS 22개 | 설계 1장 |
| 리스 | 60초 (집을 때, 호출 직전 재연장) | 설계 2장 |
| 연결 타임아웃 / 응답 타임아웃 | 2초 / 20초 | 설계 |
| 최대 시도 횟수 | 5회 | 설계 4장 |
| 재시도 간격 | 지수 백오프 `30초 × 2^(attempt_count − 1)`, 상한 5분, 지터 ±20%. 실제로 쓰이는 대기는 30초 → 1분 → 2분 → 4분 (5번째 실패는 FAILED라 대기 없음) | 설계 4장 |
| 정리 작업 주기 | 30초, ShedLock | 설계 3장 |

모든 값은 `application.yml`의 `notification.*` 아래 설정으로 둔다. 테스트에서는 짧게 덮어쓴다 (백오프 0초, 응답 타임아웃 1초 등).

### 6.2 디스패처 (채널별 1개, 모든 서버에서 실행)

1. `n = 발송 스레드의 빈 개수`. 0이면 1초 쉰다.
2. ① 집기 (한 트랜잭션, 바로 커밋)
   ```sql
   UPDATE notification
      SET status = 'PROCESSING', lock_token = gen_random_uuid(), locked_by = #{serverId},
          locked_until = now() + make_interval(secs => #{leaseSeconds})
    WHERE id IN (SELECT id FROM notification
                  WHERE status = 'PENDING' AND channel = #{channel} AND next_attempt_at <= now()
                    AND NOT EXISTS (SELECT 1 FROM channel_control c WHERE c.channel = #{channel} AND c.paused)
                  ORDER BY next_attempt_at
                  LIMIT #{n}
                  FOR UPDATE SKIP LOCKED)
   RETURNING id, lock_token, recipient, title, body;
   ```
3. 집힌 건을 발송 스레드에 하나씩 넘긴다. 집힌 건수가 n보다 적으면 1초 쉬고, n과 같으면 바로 1번으로.

발송 스레드 풀 규칙 (리스 보호에 필수)

- **대기열 없는 풀**로 만든다 (`SynchronousQueue`, 최대 22). 집은 건이 줄을 서면 그동안 리스가 흐른다.
- 빈 개수는 `Semaphore(22)`로 관리한다. 디스패처가 집은 건수만큼 획득하고, 워커가 끝날 때 반납한다. 획득은 디스패처 스레드 하나만 하므로 "확인 후 획득" 사이에 빈 개수가 줄지 않는다.

### 6.3 발송 워커 (알림 1건 = 스레드 1개)

1. ②-b 소유권 확인 + 리스 연장 + 시도 기록 (한 트랜잭션)
   ```sql
   UPDATE notification
      SET locked_until = now() + make_interval(secs => #{leaseSeconds}), attempt_count = attempt_count + 1
    WHERE id = #{id} AND lock_token = #{lockToken} AND status = 'PROCESSING'
   RETURNING attempt_count;
   -- 0행이면 소유권 상실 → 호출하지 않고 종료

   INSERT INTO notification_attempt (notification_id, attempt_no, started_at)
   SELECT #{id}, COALESCE(MAX(attempt_no), 0) + 1, now()
     FROM notification_attempt WHERE notification_id = #{id}
   RETURNING attempt_no;
   ```
   - `attempt_no`는 `attempt_count`와 별개의 이력 순번이다 (401·403 되돌림 뒤에도 겹치지 않음).
2. 업체 호출 (트랜잭션 밖, DB 커넥션을 잡지 않는다)
3. 응답 분류 (6.4)
4. ③ 결과 기록 (한 트랜잭션)
   ```sql
   UPDATE notification_attempt
      SET result = #{result}, error_code = #{errorCode}, finished_at = now()
    WHERE notification_id = #{id} AND attempt_no = #{attemptNo};

   UPDATE notification
      SET status = #{nextStatus},
          next_attempt_at = CASE WHEN #{retryDelaySeconds}::int IS NULL THEN next_attempt_at
                                 ELSE now() + make_interval(secs => #{retryDelaySeconds}) END,
          lock_token = NULL, locked_by = NULL, locked_until = NULL
    WHERE id = #{id} AND lock_token = #{lockToken} AND status = 'PROCESSING';
   ```
   - 두 번째 UPDATE가 0행이면 소유권을 잃은 것이다 (정리 작업이 이미 회수). 시도 이력은 남기고 상태는 건드리지 않는다. 경고 로그를 남긴다.
5. 401·403이면 4번의 두 번째 UPDATE 대신 아래를 같은 트랜잭션에서 실행한다.
   ```sql
   UPDATE notification
      SET status = 'PENDING', next_attempt_at = now(), attempt_count = attempt_count - 1,
          lock_token = NULL, locked_by = NULL, locked_until = NULL
    WHERE id = #{id} AND lock_token = #{lockToken} AND status = 'PROCESSING';

   INSERT INTO channel_control (channel, paused, reason, paused_at)
   VALUES (#{channel}, true, 'AUTH_ERROR ' || #{errorCode}, now())
   ON CONFLICT (channel) DO UPDATE
      SET paused = true, reason = EXCLUDED.reason, paused_at = EXCLUDED.paused_at
    WHERE channel_control.paused = false;
   ```
6. 끝나면 Semaphore를 반납한다 (예외가 나도 반드시 `finally`에서).

### 6.4 응답 분류

| 업체 응답 | `result` | `error_code` | 다음 상태 |
|---|---|---|---|
| 2xx | `SUCCESS` | NULL | `SENT` |
| 500·502·503, 429, 408 | `RETRYABLE_ERROR` | HTTP 코드 | 시도 횟수 < 5면 `PENDING`(백오프), 5면 `FAILED` |
| 연결 타임아웃, 연결 거부 | `RETRYABLE_ERROR` | `CONNECT_TIMEOUT` / `CONNECT_FAILED` | 위와 같음 (요청이 업체에 닿지 않았으므로 안전하게 재시도) |
| 400·404·422 및 그 밖의 4xx | `INVALID_REQUEST` | HTTP 코드 | `FAILED` |
| 401·403 | `AUTH_ERROR` | HTTP 코드 | `PENDING` + 채널 중지 (6.3의 5번) |
| 응답 타임아웃, 504, 요청 전송 후 연결 끊김 | `RESPONSE_TIMEOUT` | `READ_TIMEOUT` / `504` / `IO_ERROR` | `UNKNOWN` (자동 재발송 안 함) |

- 연결 타임아웃과 응답 타임아웃은 **반드시 구분**한다. `RestClient`는 둘 다 `ResourceAccessException`으로 감싸므로 원인 예외(`HttpConnectTimeoutException`·`ConnectException` vs `HttpTimeoutException`)를 꺼내 판정한다. 이 분류는 단위 테스트로 고정한다.
- 판정 불가한 예외는 보수적으로 `RESPONSE_TIMEOUT` → `UNKNOWN`으로 본다 (중복 발송보다 확인 요청이 낫다).

### 6.5 정리 작업 (30초, ShedLock으로 한 대만)

한 트랜잭션에서 순서대로 실행한다.

```sql
-- 1) 호출 중 다운: 열린 시도가 있으면 UNKNOWN, 그 시도를 LEASE_EXPIRED로 닫는다
WITH lost AS (
  UPDATE notification n
     SET status = 'UNKNOWN', lock_token = NULL, locked_by = NULL, locked_until = NULL
   WHERE n.status = 'PROCESSING' AND n.locked_until < now()
     AND EXISTS (SELECT 1 FROM notification_attempt a WHERE a.notification_id = n.id AND a.finished_at IS NULL)
  RETURNING n.id
)
UPDATE notification_attempt
   SET result = 'LEASE_EXPIRED', finished_at = now()
 WHERE notification_id IN (SELECT id FROM lost) AND finished_at IS NULL;

-- 2) 호출 전 다운: 열린 시도가 없으면 PENDING (바로 다시 집힌다)
UPDATE notification n
   SET status = 'PENDING', lock_token = NULL, locked_by = NULL, locked_until = NULL
 WHERE n.status = 'PROCESSING' AND n.locked_until < now()
   AND NOT EXISTS (SELECT 1 FROM notification_attempt a WHERE a.notification_id = n.id AND a.finished_at IS NULL);
```

- 회수한 건수를 INFO 로그로 남긴다.

### 6.6 종료 처리

- 종료 신호를 받으면 디스패처는 더 집지 않는다. 진행 중인 호출은 응답 타임아웃(20초)까지 기다린다.
- 그 안에 못 끝낸 건은 리스 만료 후 정리 작업이 회수한다 (별도 처리 없음).

---

## 7. 가짜 외부 업체 (SMS)

같은 애플리케이션을 `fake-vendor` 프로필로 띄운 별도 프로세스다. 알림 서버와 HTTP로 통신해야 연결·응답 타임아웃이 실제로 발생한다. `fake-vendor` 프로필에서는 디스패처·정리 작업·DB 연결을 켜지 않는다.

### 7.1 발송 API

`POST /fake-sms/send` 요청 `{ "to": "...", "text": "..." }` → 성공 시 `200 { "messageId": "..." }`

### 7.2 동작 설정

| 설정 | 기본값 | 동작 |
|---|---|---|
| `failureRate` | 0.2 | 이 확률로 503 응답 |
| `slowRate` | 0.1 | 이 확률로 `slowDelayMs`만큼 지연 후 응답 |
| `slowDelayMs` | 5000 | 지연 시간 (응답 타임아웃 20초보다 짧음 → 느리지만 성공) |
| `timeoutRate` | 0.02 | 이 확률로 25초 지연 (응답 타임아웃 20초 초과 → UNKNOWN 시연) |
| `forcedStatus` | 없음 | 값이 있으면 모든 요청에 그 상태 코드로 응답 (예: 401, 429, 500) |

- `GET /fake-sms/config`, `PUT /fake-sms/config`로 실행 중에 바꾼다 (시연용).
- 받은 요청 수를 수신자별로 센다: `GET /fake-sms/stats` → `{ "total": 120, "byRecipient": { "010...": 1 } }`. 시연에서 "한 번만 받았다"를 보여주는 데 쓴다.

---

## 8. 테스트

모든 통합 테스트는 Testcontainers PostgreSQL 16 위에서 Flyway로 스키마를 만들고 돌린다. 업체는 WireMock으로 응답 순서를 정확히 통제한다. 테스트 설정: 백오프 0초, 응답 타임아웃 1초, 리스 짧게.

### 8.1 필수 (과제 요구 4종)

| # | 테스트 | 시나리오 | 검증 |
|---|---|---|---|
| T1 | 중복 요청 | 같은 `(X-Client-Id, Idempotency-Key)`로 **10개 스레드가 동시에** 접수 | 알림 행 1개, 10개 응답의 id가 모두 같음, 1개만 `duplicate=false` |
| T2 | 실패 후 재시도 성공 | 업체가 503 → 503 → 200 순서로 응답 | 최종 `SENT`, `attempt_count = 3`, 시도 이력 `RETRYABLE_ERROR, RETRYABLE_ERROR, SUCCESS` |
| T3 | 최대 재시도 초과 | 업체가 항상 503 | 최종 `FAILED`, 시도 5건 모두 `RETRYABLE_ERROR`, 6번째 호출 없음 (WireMock 요청 수 = 5) |
| T4 | 동시 처리 | 알림 300건을 **디스패처 2개(서버 ID 다름)**가 같은 DB에서 동시에 처리 | 300건 모두 `SENT`, WireMock 요청 수 = 300, 수신자별 요청 1번, 모든 알림의 시도 이력 1건, 두 서버가 모두 일부를 처리함 |

### 8.2 권장 (설계의 핵심 분기 확인)

| # | 테스트 | 검증 |
|---|---|---|
| T5 | 응답 타임아웃 | 업체가 응답 타임아웃보다 늦게 응답 → `UNKNOWN`, 시도 `RESPONSE_TIMEOUT`, 이후 다시 집히지 않음 |
| T6 | 정리 작업 | 리스 만료 PROCESSING 2건(열린 시도 있음/없음) → 각각 `UNKNOWN`(+시도 `LEASE_EXPIRED`) / `PENDING` |
| T7 | 소유권 상실 | 다른 `lock_token`으로 ③ 결과 기록 → 0행, 상태 그대로 |
| T8 | 401 | 업체 401 → `PENDING`, `attempt_count` 되돌림, `channel_control.paused = true`, 이후 집기에서 제외. 다음 시도의 `attempt_no`가 겹치지 않음 |
| T9 | 응답 분류 단위 테스트 | 6.4 표의 모든 행 (특히 연결 타임아웃 vs 응답 타임아웃 구분) |
| T10 | 예약 발송 | `scheduledAt`이 미래인 알림은 그 전에 집히지 않고, 시각이 지나면 집힌다 |

---

## 9. 실행과 시연

### 9.1 Docker Compose

| 서비스 | 포트 | 설명 |
|---|---|---|
| `postgres` | 5432 | PostgreSQL 16 |
| `app1` | 8080 | 알림 서버 (`SERVER_ID=app1`) |
| `app2` | 8081 | 알림 서버 (`SERVER_ID=app2`) |
| `fake-vendor` | 9090 | 가짜 SMS 업체 (같은 이미지, `fake-vendor` 프로필) |

- `docker compose up --build` 한 줄로 빌드와 실행이 끝나야 한다 (멀티 스테이지 Dockerfile에서 Gradle 빌드).
- 비밀번호 등은 compose 파일의 로컬 전용 값으로 둔다. `.env`나 실제 비밀값을 커밋하지 않는다.

### 9.2 README에 넣을 시연 순서

1. 접수: app1(8080)으로 알림 여러 건, app2(8081)로 같은 멱등키 재요청 → 같은 id
2. 조회: 상태와 시도 이력 확인 (재시도 이력이 보임)
3. 두 서버 분담: 로그의 `serverId`와 집은 건수
4. 가짜 업체 `forcedStatus=500` → 재시도 후 `FAILED`
5. 가짜 업체 `timeoutRate=1` → `UNKNOWN`
6. `GET /fake-sms/stats`로 수신자별 1번씩만 받았음을 확인
7. 운영자 SQL: UNKNOWN·FAILED 재발송, 채널 중지 해제

로그 규칙: 집기·결과 기록·정리 작업 로그에 `serverId`, 알림 id, 결과를 남긴다.

---

## 10. 프로젝트 구조 (권장)

```
src/main/java/.../notification
  api/          접수·조회 컨트롤러, 요청·응답 DTO, 예외 처리
  intake/       접수 서비스 (멱등 처리)
  dispatch/     디스패처, 발송 워커, 스레드 풀·Semaphore
  vendor/       업체 클라이언트 인터페이스, SMS 클라이언트, 응답 분류기
  cleanup/      정리 작업 (ShedLock)
  fakevendor/   가짜 업체 (fake-vendor 프로필에서만 활성)
  mapper/       MyBatis 매퍼 인터페이스
src/main/resources
  mapper/*.xml
  db/migration/V1__init.sql
```

---

## 11. 마일스톤

각 마일스톤은 테스트가 통과한 상태로 끝내고 의미 단위로 커밋한다.

| M | 내용 | 완료 조건 |
|---|---|---|
| M0 | 프로젝트 골격: Gradle, Spring Boot 3.x, MyBatis, Flyway(V1), Testcontainers 기반 테스트 베이스, compose(postgres만) | 빈 컨텍스트 테스트 통과, 스키마 생성 확인 |
| M1 | 접수·조회 API, 멱등 처리 | T1 통과 |
| M2 | 업체 클라이언트(타임아웃), 응답 분류기, 가짜 업체 | T9 통과, 가짜 업체 단독 실행 확인 |
| M3 | 디스패처·발송 워커·재시도·401/403 | T2, T3, T4, T5, T7, T8, T10 통과 |
| M4 | 정리 작업 + ShedLock | T6 통과 |
| M5 | compose 완성(app1·app2·fake-vendor), README, 시연 순서 검증 | `docker compose up --build`로 9.2 시연이 실제로 됨 |

---

## 12. 이 PRD에서 새로 정한 값 (설계 문서에 없던 것 — 검토 필요)

| 항목 | 정한 값 |
|---|---|
| 호출 서비스 식별 헤더 | `X-Client-Id` |
| 중복 접수 응답 | 새 접수와 같은 `202`, 본문에 `duplicate: true` |
| 같은 멱등키·다른 본문 | 비교하지 않고 기존 건 반환 |
| 조회 권한 | 접수한 `X-Client-Id`만 조회, 다르면 404 |
| 활성 채널 | SMS만 접수, 나머지는 400 |
| lock_token 발급 | 집기 UPDATE에서 행마다 `gen_random_uuid()` |
| 판정 불가 예외 | `RESPONSE_TIMEOUT` → `UNKNOWN` |
| 재시도 지터 | ±20% (여러 건이 같은 순간에 몰려 재시도하지 않게) |
| 가짜 업체 기본 확률 | 실패 20%, 지연 10%(5초), 타임아웃 2%(25초) |
| 테스트 업체 | WireMock (응답 순서를 정확히 통제하기 위해) |
| 포트 | app1 8080, app2 8081, fake-vendor 9090 |