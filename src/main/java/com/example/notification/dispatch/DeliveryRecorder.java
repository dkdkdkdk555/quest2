package com.example.notification.dispatch;

import com.example.notification.domain.Channel;
import com.example.notification.mapper.DispatchMapper;
import com.example.notification.vendor.Classification;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 발송 워커의 DB 단계. 단계마다 트랜잭션 하나 (PLAN §2.3).
 * 업체 호출은 이 빈 밖(트랜잭션 밖)에서 한다. 워커와 다른 빈이어야 @Transactional 프록시가 걸린다.
 */
@Profile("!fake-vendor")
@Component
public class DeliveryRecorder {

    private final DispatchMapper dispatchMapper;
    private final long leaseSeconds;

    public DeliveryRecorder(DispatchMapper dispatchMapper, DispatchProperties properties) {
        this.dispatchMapper = dispatchMapper;
        this.leaseSeconds = properties.lease().toSeconds();
    }

    /** ②-b 소유권 확인 + 리스 연장 + 시도 기록. 소유권을 잃었으면 empty (호출하지 않는다). */
    @Transactional
    public Optional<Claim> claim(long id, UUID lockToken) {
        Integer attemptCount = dispatchMapper.claim(id, lockToken, leaseSeconds);
        if (attemptCount == null) {
            return Optional.empty();
        }
        int attemptNo = dispatchMapper.insertAttempt(id);
        return Optional.of(new Claim(attemptCount, attemptNo));
    }

    /**
     * ③ 결과 기록. 시도 이력은 항상 남기고, 알림 상태는 소유권이 있을 때만 바꾼다.
     *
     * @return 알림 상태를 바꿨으면 true, 소유권을 잃었으면 false
     */
    @Transactional
    public boolean record(long id, UUID lockToken, int attemptNo, Classification classification, Decision decision) {
        dispatchMapper.finishAttempt(id, attemptNo, classification.result(), classification.errorCode());
        return dispatchMapper.recordResult(id, lockToken, decision.nextStatus(), decision.retryDelaySeconds()) == 1;
    }

    /**
     * 401·403: 시도 이력 기록 + PENDING 되돌림(attempt_count−1) + 채널 중지를 한 트랜잭션에서 (PRD 6.3-5).
     *
     * @return 알림을 되돌렸으면 true, 소유권을 잃었으면 false
     */
    @Transactional
    public boolean recordAuthError(Channel channel, long id, UUID lockToken, int attemptNo, Classification classification) {
        dispatchMapper.finishAttempt(id, attemptNo, classification.result(), classification.errorCode());
        int reverted = dispatchMapper.revertForAuthError(id, lockToken);
        dispatchMapper.pauseChannel(channel, classification.errorCode());
        return reverted == 1;
    }
}
