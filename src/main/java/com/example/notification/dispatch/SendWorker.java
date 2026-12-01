package com.example.notification.dispatch;

import com.example.notification.domain.AttemptResult;
import com.example.notification.mapper.PickedNotification;
import com.example.notification.vendor.Classification;
import com.example.notification.vendor.VendorClient;
import com.example.notification.vendor.VendorMessage;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 발송 워커 (PRD 6.3). 알림 1건 = 발송 스레드 1개.
 * ②-b 소유권 확인·시도 기록 → 업체 호출(트랜잭션 밖) → 응답 분류 → ③ 결과 기록.
 * 예외가 나도 상태를 메모리에서 재시도하지 않는다. 리스가 끝나면 정리 작업이 회수한다.
 */
class SendWorker {

    private static final Logger log = LoggerFactory.getLogger(SendWorker.class);

    private final String serverId;
    private final VendorClient vendorClient;
    private final DeliveryRecorder recorder;
    private final RetryPolicy retryPolicy;

    SendWorker(String serverId, VendorClient vendorClient, DeliveryRecorder recorder, RetryPolicy retryPolicy) {
        this.serverId = serverId;
        this.vendorClient = vendorClient;
        this.recorder = recorder;
        this.retryPolicy = retryPolicy;
    }

    void process(PickedNotification notification) {
        long id = notification.id();
        try {
            Optional<Claim> claimed = recorder.claim(id, notification.lockToken());
            if (claimed.isEmpty()) {
                log.warn("[serverId={}] id={} 소유권 상실 — 업체를 호출하지 않음", serverId, id);
                return;
            }
            Claim claim = claimed.get();

            Classification outcome = vendorClient.send(
                    new VendorMessage(notification.recipient(), notification.title(), notification.body()));

            if (outcome.result() == AttemptResult.AUTH_ERROR) {
                boolean owned = recorder.recordAuthError(
                        vendorClient.channel(), id, notification.lockToken(), claim.attemptNo(), outcome);
                log.warn("[serverId={}] id={} attemptNo={} result={} errorCode={} → PENDING(시도 횟수 되돌림), {} 채널 중지{}",
                        serverId, id, claim.attemptNo(), outcome.result(), outcome.errorCode(), vendorClient.channel(),
                        owned ? "" : " (소유권 상실: 알림 상태는 그대로)");
                return;
            }

            Decision decision = retryPolicy.decide(outcome.result(), claim.attemptCount());
            boolean owned = recorder.record(id, notification.lockToken(), claim.attemptNo(), outcome, decision);
            if (owned) {
                log.info("[serverId={}] id={} attemptNo={} result={} errorCode={} → {}{}",
                        serverId, id, claim.attemptNo(), outcome.result(), outcome.errorCode(), decision.nextStatus(),
                        decision.retryDelaySeconds() == null ? "" : " (" + decision.retryDelaySeconds() + "초 후 재시도)");
            } else {
                log.warn("[serverId={}] id={} attemptNo={} result={} 기록 — 소유권 상실로 알림 상태는 그대로",
                        serverId, id, claim.attemptNo(), outcome.result());
            }
        } catch (RuntimeException e) {
            log.error("[serverId={}] id={} 처리 중 오류 — 리스 만료 후 정리 작업이 회수", serverId, id, e);
        }
    }
}
