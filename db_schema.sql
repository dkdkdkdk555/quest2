-- =============================================================================
-- 알림 발송 서버 — DB 스키마 (PostgreSQL 16)
-- =============================================================================
-- 테이블 4개
--   notification          알림 1건 = 행 1개. 접수 기록이자 발송 대기열(큐)이자 현재 상태
--   notification_attempt  업체 호출 1번 = 행 1개. 시도 이력
--   channel_control       401·403을 받은 채널의 자동 중지 상태
--   shedlock              정리 작업을 서버 한 대만 돌리기 위한 락 (ShedLock 라이브러리 규격)
--
-- 공통 규칙
--   - 데이터 접근은 MyBatis. 집기·조건부 UPDATE를 SQL 그대로 쓴다
--   - 모든 시각은 timestamptz. 리스·재시도 시각의 비교는 항상 DB의 now()로 한다
--     → 서버 2대의 시계가 조금 달라도 리스 판정이 어긋나지 않는다
--   - 상태·구분 값은 varchar + CHECK 제약 (enum 타입은 값 추가 시 ALTER TYPE이 필요해서 피함)
--   - 상태 값은 SQL에 리터럴로 쓴다 (status = 'PENDING').
--     부분 인덱스는 WHERE 조건이 쿼리에 그대로 있어야 쓰인다. #{status}처럼 바인드하면
--     PreparedStatement의 일반 실행 계획에서 부분 인덱스를 못 쓸 수 있다
--   - 쓰기가 많은 테이블이다 (알림 1건당 INSERT 1번 + UPDATE 4번 안팎).
--     인덱스 하나가 늘 때마다 모든 쓰기가 느려지므로 실제로 도는 쿼리에 필요한 것만 둔다
--
-- 범위 밖 (적기만 함)
--   - 보관 기간과 파티셔닝: 하루 50만 건이면 1년에 약 1.8억 행이다. 운영이라면 created_at 기준
--     월 단위 파티션과 보관 기간 후 삭제를 둔다. 과제 범위에서는 다루지 않는다
--   - 알림 유효 기한(만료 시각): 이번 범위에서 다루지 않는다
-- =============================================================================


-- =============================================================================
-- 1. notification — 알림
-- =============================================================================
CREATE TABLE notification (
    id                  bigint       GENERATED ALWAYS AS IDENTITY PRIMARY KEY,

    -- 접수 정보 (접수 후 바뀌지 않음)
    client_id           varchar(50)  NOT NULL,
    idempotency_key     varchar(200) NOT NULL,
    channel             varchar(10)  NOT NULL,
    recipient           varchar(512) NOT NULL,
    title               varchar(200),
    body                text         NOT NULL,
    scheduled_at        timestamptz,

    -- 발송 상태
    status              varchar(12)  NOT NULL DEFAULT 'PENDING',
    attempt_count       integer      NOT NULL DEFAULT 0,
    next_attempt_at     timestamptz  NOT NULL,

    -- 처리 중 소유권 (PROCESSING일 때만 값이 있다)
    lock_token          uuid,
    locked_by           varchar(100),
    locked_until        timestamptz,

    created_at          timestamptz  NOT NULL DEFAULT now(),

    CONSTRAINT uq_notification_idempotency UNIQUE (client_id, idempotency_key),
    CONSTRAINT chk_notification_channel CHECK (channel IN ('EMAIL', 'SMS', 'PUSH')),
    CONSTRAINT chk_notification_status CHECK (status IN ('PENDING', 'PROCESSING', 'SENT', 'FAILED', 'UNKNOWN')),
    CONSTRAINT chk_notification_attempt_count CHECK (attempt_count >= 0),
    -- PROCESSING이면 소유권 3개가 모두 있고, 아니면 모두 비어 있어야 한다.
    -- 결과 기록·되돌림·정리 작업 중 하나라도 소유권 해제를 빠뜨리면 DB가 거부한다
    CONSTRAINT chk_notification_lock CHECK (
        (status =  'PROCESSING' AND lock_token IS NOT NULL AND locked_by IS NOT NULL AND locked_until IS NOT NULL) OR
        (status <> 'PROCESSING' AND lock_token IS NULL     AND locked_by IS NULL     AND locked_until IS NULL)
    )
);

-- [인덱스 1] uq_notification_idempotency (client_id, idempotency_key) — 위 UNIQUE 제약이 만든다
--   쓰는 곳: 접수 API의 INSERT ... ON CONFLICT (client_id, idempotency_key) DO NOTHING,
--            충돌 시 기존 알림 id를 찾는 SELECT
--   이유: 호출 서비스가 같은 요청을 재전송해도 알림은 한 건만 생기게 하는 최종 방어선.
--         애플리케이션에서 "있는지 확인 후 INSERT"를 하면 두 서버가 동시에 확인할 때 둘 다 통과한다.
--         client_id를 앞에 둔 이유: 멱등키는 호출 서비스가 정하는 값이라 서비스끼리 겹칠 수 있다

-- [인덱스 2] 집기용 — 발송 대기 중인 알림만 담는 부분 인덱스
CREATE INDEX ix_notification_pending ON notification (channel, next_attempt_at)
    WHERE status = 'PENDING';
--   쓰는 곳: ① 집기 (디스패처가 채널별로 1초마다)
--            WHERE status = 'PENDING' AND channel = :channel AND next_attempt_at <= now()
--            ORDER BY next_attempt_at LIMIT :n FOR UPDATE SKIP LOCKED
--            + 지표 "발송 시각이 지난 PENDING 중 가장 오래된 건의 대기 시간"
--   이유: 1초마다 채널 3개 × 서버 2대가 실행하는 가장 잦은 쿼리다.
--         - 부분 인덱스라 PENDING인 행만 들어 있다. 발송이 끝난 수억 행이 쌓여도 인덱스 크기는
--           "지금 대기 중인 건수"만큼만 유지된다
--         - (channel, next_attempt_at) 순서라 채널을 고른 뒤 발송 시각 순으로 읽다가 n건에서 멈춘다.
--         - 즉시 발송·예약 발송·재시도 대기가 모두 next_attempt_at 하나로 표현되므로 인덱스도 하나면 된다

-- [인덱스 3] 정리 작업용 — 처리 중인 알림만 담는 부분 인덱스
CREATE INDEX ix_notification_processing ON notification (locked_until)
    WHERE status = 'PROCESSING';
--   쓰는 곳: 정리 작업 (30초마다, ShedLock으로 한 대만)
--            WHERE status = 'PROCESSING' AND locked_until < now()
--            + 지표 "처리 중 건수"
--   이유: PROCESSING은 동시 발송 스레드 수(서버당 66개)를 넘지 않아서 인덱스가 아주 작다.
--         인덱스가 없으면 30초마다 전체 테이블을 훑게 된다

-- [인덱스 4] UNKNOWN 처리용 — 결과를 모르는 알림만 담는 부분 인덱스
CREATE INDEX ix_notification_unknown ON notification (created_at)
    WHERE status = 'UNKNOWN';
--   쓰는 곳: 운영자의 UNKNOWN 목록 조회 (오래된 순) + 경고 알람 "새 UNKNOWN 발생"
--   이유: UNKNOWN은 자동 재발송하지 않으므로 운영자가 하나씩 확인해야 한다.
--         확인 후 재발송하면 PENDING으로 빠지므로 인덱스에는 "아직 처리 안 한 UNKNOWN"만 남는다

-- 넣지 않은 인덱스
--   - status 단독 인덱스: SENT가 대부분이라 선택도가 낮고, 필요한 상태는 위 부분 인덱스들로 충분하다.
--     SENT·FAILED 건수 지표는 DB를 세지 않고 결과 기록 시점에 Micrometer 카운터로 올린다
--   - created_at 단독 인덱스: 기간별 목록 조회 API가 범위에 없다

COMMENT ON TABLE  notification IS '알림. 접수 기록이자 발송 대기열(DB를 큐로 사용)이자 현재 상태. 접수와 큐 적재가 INSERT 한 번이라 접수 성공(202) 후에는 서버가 죽어도 유실되지 않는다. 수신자 1명 = 알림 1건';
COMMENT ON COLUMN notification.id              IS '알림 ID';
COMMENT ON COLUMN notification.client_id       IS '호출 서비스 ID. 인증된 호출 서비스 식별값 (인증 방식은 범위 밖)';
COMMENT ON COLUMN notification.idempotency_key IS '멱등키. 호출 서비스가 업무 ID로 만든다 (예: order-12345:shipped:sms). 같은 (client_id, 멱등키)는 한 건만 접수. 영구 보관하므로 만료 없음';
COMMENT ON COLUMN notification.channel         IS '채널. EMAIL·SMS·PUSH. 채널마다 업체·발송 스레드·호출 허용량·서킷 브레이커가 따로 있다';
COMMENT ON COLUMN notification.recipient       IS '수신자. 이메일 주소·휴대폰 번호·푸시 토큰 중 채널에 맞는 값';
COMMENT ON COLUMN notification.title           IS '제목. 이메일 제목·푸시 제목. SMS는 비어 있음';
COMMENT ON COLUMN notification.body            IS '본문';
COMMENT ON COLUMN notification.scheduled_at    IS '예약 발송 시각. 비어 있으면 즉시 발송. 접수 시 next_attempt_at의 초기값이 되며, 요청 원본 기록용으로 남긴다';
COMMENT ON COLUMN notification.status          IS '상태. PENDING 대기(즉시·예약·재시도) / PROCESSING 처리 중 / SENT 발송 성공 / FAILED 실패 확정 / UNKNOWN 결과 모름(운영자 확인 필요)';
COMMENT ON COLUMN notification.attempt_count   IS '시도 횟수. 최대 시도 횟수(5회) 판정용 예산. 소유권 확인 단계(②-b)에서 +1, 401·403이면 -1 (알림 탓이 아니므로 횟수에서 뺌)';
COMMENT ON COLUMN notification.next_attempt_at IS '다음 발송 가능 시각. 즉시 발송은 접수 시각, 예약 발송은 예약 시각, 재시도는 백오프 후 시각, 브레이커 열림은 대기 후 시각. 집기는 이 값이 now() 이하인 PENDING만 집는다';
COMMENT ON COLUMN notification.lock_token      IS '소유권 토큰. 집을 때 건마다 새로 발급. 이후 모든 UPDATE에 조건으로 걸어, 소유권을 잃은 스레드(같은 서버의 다른 스레드 포함)가 상태를 덮어쓰지 못하게 한다';
COMMENT ON COLUMN notification.locked_by       IS '처리 서버. 집은 서버 ID. 조회·장애 분석용이며 판정에는 쓰지 않는다 (판정은 lock_token)';
COMMENT ON COLUMN notification.locked_until    IS '리스 만료 시각. 집을 때 now()+60초, 호출 직전에 다시 연장. 지나면 정리 작업이 회수한다. 응답 타임아웃(20초)보다 길어야 한다';
COMMENT ON COLUMN notification.created_at      IS '접수 시각';


-- =============================================================================
-- 2. notification_attempt — 발송 시도 이력
-- =============================================================================
CREATE TABLE notification_attempt (
    notification_id     bigint       NOT NULL REFERENCES notification (id),
    attempt_no          integer      NOT NULL,
    started_at          timestamptz  NOT NULL DEFAULT now(),
    finished_at         timestamptz,
    result              varchar(20),
    error_code          varchar(50),

    -- [인덱스 5] PK (notification_id, attempt_no)
    CONSTRAINT pk_notification_attempt PRIMARY KEY (notification_id, attempt_no),
    CONSTRAINT chk_attempt_no CHECK (attempt_no >= 1),
    CONSTRAINT chk_attempt_result CHECK (result IN (
        'SUCCESS',          -- 2xx
        'RETRYABLE_ERROR',  -- 5xx·429·408·연결 실패(연결 타임아웃 포함) → 재시도 또는 최대 횟수 도달 시 FAILED
        'INVALID_REQUEST',  -- 400·404·422 → FAILED
        'AUTH_ERROR',       -- 401·403 → PENDING 되돌림 + 채널 중지
        'RESPONSE_TIMEOUT', -- 응답 타임아웃 → UNKNOWN
        'LEASE_EXPIRED'     -- 호출 중 서버 다운 등으로 리스가 끝남. 정리 작업이 닫는다 → UNKNOWN
    )),
    -- 끝난 시도는 결과가 있고, 진행 중인 시도는 결과가 없다
    CONSTRAINT chk_attempt_finished CHECK ((finished_at IS NULL) = (result IS NULL))
);

-- [인덱스 5] pk_notification_attempt (notification_id, attempt_no) — 위 PK가 만든다
--   쓰는 곳: ③ 결과 기록   WHERE notification_id = :id AND attempt_no = :attemptNo
--            상태 조회 API  WHERE notification_id = :id ORDER BY attempt_no
--            정리 작업      EXISTS (... WHERE notification_id = n.id AND finished_at IS NULL)
--            시도 순번 계산 SELECT max(attempt_no) ... WHERE notification_id = :id
--   이유: 이 테이블의 모든 조회가 "알림 하나의 시도들"이라 notification_id가 앞에 오는 PK 하나로 끝난다.
--         알림당 시도는 많아야 5~10행이라 finished_at 조건은 PK로 찾은 뒤 걸러도 충분하다.
--         같은 알림에 같은 순번의 시도가 두 번 기록되는 것도 PK가 막는다.
--         FK(notification_id)도 이 PK의 앞 컬럼으로 커버되므로 FK용 인덱스를 따로 만들지 않는다


COMMENT ON TABLE  notification_attempt IS '발송 시도 이력. 업체 호출 1번 = 행 1개. 호출 직전에 started_at만 넣어 먼저 기록(write-ahead)하고, 응답 후 결과를 채운다. 정리 작업은 "끝나지 않은 시도가 있는가"로 호출 전 다운(PENDING)과 호출 중 다운(UNKNOWN)을 나눈다. 브레이커 열림으로 호출하지 않은 경우는 기록하지 않는다';
COMMENT ON COLUMN notification_attempt.notification_id IS '알림 ID';
COMMENT ON COLUMN notification_attempt.attempt_no      IS '시도 순번. 이 알림의 이력에서 1부터 1씩 증가. attempt_count와 별개 값이다 (401·403으로 attempt_count를 되돌리거나 운영자 재발송을 해도 이력 순번은 계속 증가)';
COMMENT ON COLUMN notification_attempt.started_at      IS '시도 시작 시각. 업체 호출 직전';
COMMENT ON COLUMN notification_attempt.finished_at     IS '시도 종료 시각. 비어 있으면 호출 중이거나 결과를 기록하지 못한 것';
COMMENT ON COLUMN notification_attempt.result          IS '결과. SUCCESS / RETRYABLE_ERROR / INVALID_REQUEST / AUTH_ERROR / RESPONSE_TIMEOUT / LEASE_EXPIRED';
COMMENT ON COLUMN notification_attempt.error_code      IS '오류 코드. 업체 HTTP 상태 코드(예: 503) 또는 CONNECT_TIMEOUT·CONNECT_FAILED·READ_TIMEOUT. 성공이면 비어 있음';


-- =============================================================================
-- 3. channel_control — 채널 제어
-- =============================================================================
CREATE TABLE channel_control (
    -- [인덱스 6] PK (channel)
    channel             varchar(10)  PRIMARY KEY,
    paused              boolean      NOT NULL DEFAULT false,
    reason              varchar(100),
    paused_at           timestamptz,

    CONSTRAINT chk_channel_control_channel CHECK (channel IN ('EMAIL', 'SMS', 'PUSH'))
);

-- [인덱스 6] PK (channel) — 행이 채널 수(3)만큼뿐이다
--   쓰는 곳: 401·403 시 INSERT ... ON CONFLICT (channel) DO UPDATE ... WHERE channel_control.paused = false
--            운영자 해제 UPDATE ... WHERE channel = :channel
--            집기의 NOT EXISTS (SELECT 1 FROM channel_control WHERE channel = :channel AND paused)
--   이유: ON CONFLICT 대상이 되려면 channel에 유니크 인덱스가 있어야 한다. 그 외 인덱스는 필요 없다

-- 서킷 브레이커 상태를 여기 두지 않은 이유: 브레이커는 서버마다 메모리(Resilience4j)에서 자동으로 열리고 닫힌다.
-- 이 테이블은 사람이 풀어야 하는 중지(인증 오류)만 담는다. 서버 2대가 모두 봐야 하고 재시작해도 유지돼야 해서 DB에 둔다
-- notification.channel과 FK로 잇지 않은 이유: 행이 없으면 "중지 아님"으로 보면 되고, 첫 401·403 때 upsert로 생긴다

COMMENT ON TABLE  channel_control IS '채널 제어. 업체가 401·403(인증 오류)을 주면 그 채널을 자동 중지하고, 운영자가 인증 정보를 고친 뒤 해제한다. 중지된 채널의 알림은 집지 않고 PENDING으로 기다린다. 서버 2대가 공유하고 재시작 후에도 유지되도록 DB에 둔다';
COMMENT ON COLUMN channel_control.channel   IS '채널. EMAIL·SMS·PUSH';
COMMENT ON COLUMN channel_control.paused    IS '중지 여부. true면 집기에서 제외';
COMMENT ON COLUMN channel_control.reason    IS '중지 사유. 예: AUTH_ERROR 401';
COMMENT ON COLUMN channel_control.paused_at IS '중지 시각. 첫 중지 시각만 기록 (이미 중지 상태면 upsert가 덮어쓰지 않음)';


-- =============================================================================
-- 4. shedlock — 스케줄 작업 락 (ShedLock 라이브러리 규격 그대로)
-- =============================================================================
CREATE TABLE shedlock (
    -- [인덱스 7] PK (name)
    name                varchar(64)  NOT NULL PRIMARY KEY,
    lock_until          timestamp    NOT NULL,
    locked_at           timestamp    NOT NULL,
    locked_by           varchar(255) NOT NULL
);

-- [인덱스 7] PK (name) — 작업 이름당 1행. 이 과제에서는 정리 작업 1행뿐
--   이유: ShedLock이 "name이 같고 lock_until이 지난 행"을 UPDATE하는 방식으로 락을 잡는다. 라이브러리가 요구하는 구조다
--   설정: usingDbTime()으로 DB 시각을 쓴다 (서버 시계 차이 배제)
--   정합성은 이 락이 아니라 정리 작업 UPDATE의 조건(status = 'PROCESSING' AND locked_until < now())이 지킨다.
--   이 락은 두 서버가 같은 일을 두 번 하는 낭비와 중복 알람을 줄이는 용도다

COMMENT ON TABLE  shedlock IS '스케줄 작업 락. 정리 작업(30초 주기)을 서버 2대 중 한 대만 실행하게 한다. ShedLock 라이브러리가 정한 테이블 구조를 그대로 쓴다';
COMMENT ON COLUMN shedlock.name       IS '작업 이름';
COMMENT ON COLUMN shedlock.lock_until IS '락 만료 시각. 이 시각까지 다른 서버는 같은 작업을 실행하지 않는다';
COMMENT ON COLUMN shedlock.locked_at  IS '락 획득 시각';
COMMENT ON COLUMN shedlock.locked_by  IS '락을 잡은 서버';