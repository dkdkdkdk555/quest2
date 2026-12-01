package com.example.notification.intake;

import com.example.notification.domain.Channel;
import com.example.notification.domain.NotificationStatus;
import com.example.notification.mapper.IdAndStatus;
import com.example.notification.mapper.NewNotification;
import com.example.notification.mapper.NotificationMapper;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/**
 * 발송 요청 접수 (PRD 5.1).
 *
 * <p>중복 차단은 DB의 UNIQUE (client_id, idempotency_key)와 ON CONFLICT DO NOTHING이 맡는다.
 * 두 문장을 트랜잭션으로 묶지 않는다: 동시에 같은 키로 INSERT하면 늦은 쪽은 먼저 들어간 쪽이
 * 커밋될 때까지 기다린 뒤 DO NOTHING이 되고, 이어지는 SELECT(READ COMMITTED)가 그 행을 본다.
 */
@Profile("!fake-vendor")
@Service
public class IntakeService {

    /** 이번 구현에서 접수하는 채널 (PRD 2.2: SMS 1채널). */
    private static final Set<Channel> SUPPORTED_CHANNELS = Set.of(Channel.SMS);

    private final NotificationMapper notificationMapper;

    public IntakeService(NotificationMapper notificationMapper) {
        this.notificationMapper = notificationMapper;
    }

    public AcceptResult accept(NewNotification request) {
        if (!SUPPORTED_CHANNELS.contains(request.channel())) {
            throw new UnsupportedChannelException(request.channel());
        }

        Long id = notificationMapper.insertIfAbsent(request);
        if (id != null) {
            return new AcceptResult(id, NotificationStatus.PENDING, false);
        }

        // 같은 멱등키로 본문이 달라도 기존 건을 돌려준다 (본문 비교는 하지 않는다)
        IdAndStatus existing = notificationMapper.findIdAndStatusByKey(request.clientId(), request.idempotencyKey());
        return new AcceptResult(existing.id(), existing.status(), true);
    }
}
