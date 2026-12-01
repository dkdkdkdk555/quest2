package com.example.notification.cleanup;

import com.example.notification.dispatch.ServerId;
import com.example.notification.mapper.CleanupMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 정리 작업 본체 (PRD 6.5). 리스가 끝난 PROCESSING 알림을 회수한다.
 * 한 트랜잭션에서 순서대로: 1) 열린 시도가 있으면 UNKNOWN (호출 중 다운) 2) 없으면 PENDING (호출 전 다운).
 * 정합성은 SQL 조건(status = 'PROCESSING' AND locked_until &lt; now())이 지키므로 두 서버가 동시에 돌아도 안전하다.
 */
@Profile("!fake-vendor")
@Service
public class CleanupService {

    private static final Logger log = LoggerFactory.getLogger(CleanupService.class);

    private final CleanupMapper cleanupMapper;
    private final ServerId serverId;

    public CleanupService(CleanupMapper cleanupMapper, ServerId serverId) {
        this.cleanupMapper = cleanupMapper;
        this.serverId = serverId;
    }

    @Transactional
    public CleanupResult run() {
        CleanupResult result = new CleanupResult(cleanupMapper.reclaimToUnknown(), cleanupMapper.reclaimToPending());
        if (result.toUnknown().isEmpty() && result.toPending().isEmpty()) {
            log.debug("[serverId={}] 정리 작업: 회수 0건", serverId);
        } else {
            log.info("[serverId={}] 정리 작업: UNKNOWN {}건 ids={} (시도 LEASE_EXPIRED), PENDING {}건 ids={}",
                    serverId, result.toUnknown().size(), result.toUnknown(),
                    result.toPending().size(), result.toPending());
        }
        return result;
    }
}
