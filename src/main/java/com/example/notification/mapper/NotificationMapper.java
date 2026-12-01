package com.example.notification.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface NotificationMapper {

    /** 접수 INSERT (PRD 5.1). 멱등키가 이미 있으면 아무것도 하지 않고 null을 돌려준다. */
    Long insertIfAbsent(NewNotification notification);

    /** 멱등키 충돌 시 기존 건 조회 (PRD 5.1). */
    IdAndStatus findIdAndStatusByKey(@Param("clientId") String clientId,
                                     @Param("idempotencyKey") String idempotencyKey);

    /** 접수한 호출 서비스의 알림만 조회한다. 다른 client_id면 null. */
    NotificationRow findById(@Param("id") long id, @Param("clientId") String clientId);

    List<AttemptRow> findAttempts(@Param("notificationId") long notificationId);
}
