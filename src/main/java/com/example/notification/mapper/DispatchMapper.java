package com.example.notification.mapper;

import com.example.notification.domain.AttemptResult;
import com.example.notification.domain.Channel;
import com.example.notification.domain.NotificationStatus;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 집기·소유권 확인·결과 기록 SQL (PRD 6.2·6.3). 소유권이 필요한 UPDATE는 모두 lock_token 조건을 건다. */
@Mapper
public interface DispatchMapper {

    /** ① 집기 (PRD 6.2). */
    List<PickedNotification> pick(@Param("channel") Channel channel,
                                  @Param("serverId") String serverId,
                                  @Param("leaseSeconds") long leaseSeconds,
                                  @Param("limit") int limit);

    /** ②-b 소유권 확인 + 리스 연장 + attempt_count+1 (PRD 6.3-1). 소유권을 잃었으면 null. */
    Integer claim(@Param("id") long id, @Param("lockToken") UUID lockToken, @Param("leaseSeconds") long leaseSeconds);

    /** ②-b 시도 기록 (PRD 6.3-1). attempt_no는 attempt_count와 별개의 이력 순번이다. */
    int insertAttempt(@Param("id") long id);

    /** ③ 시도 결과 기록 (PRD 6.3-4 첫 UPDATE). */
    int finishAttempt(@Param("id") long id, @Param("attemptNo") int attemptNo,
                      @Param("result") AttemptResult result, @Param("errorCode") String errorCode);

    /** ③ 알림 상태 기록 (PRD 6.3-4 둘째 UPDATE). 0이면 소유권 상실. */
    int recordResult(@Param("id") long id, @Param("lockToken") UUID lockToken,
                     @Param("nextStatus") NotificationStatus nextStatus,
                     @Param("retryDelaySeconds") Integer retryDelaySeconds);

    /** 401·403: PENDING으로 되돌리고 attempt_count-1 (PRD 6.3-5). 0이면 소유권 상실. */
    int revertForAuthError(@Param("id") long id, @Param("lockToken") UUID lockToken);

    /** 401·403: 채널 중지 upsert (PRD 6.3-5). 이미 중지 상태면 첫 중지 시각·사유를 덮어쓰지 않는다. */
    int pauseChannel(@Param("channel") Channel channel, @Param("errorCode") String errorCode);
}
