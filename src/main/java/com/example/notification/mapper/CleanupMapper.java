package com.example.notification.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Mapper;

/** 리스 만료 회수 SQL (PRD 6.5). 로그에 알림 id를 남기기 위해 RETURNING만 더했다. */
@Mapper
public interface CleanupMapper {

    /** 호출 중 다운: 열린 시도가 있으면 UNKNOWN, 그 시도를 LEASE_EXPIRED로 닫는다. 회수한 알림 id. */
    List<Long> reclaimToUnknown();

    /** 호출 전 다운: 열린 시도가 없으면 PENDING (바로 다시 집힌다). 회수한 알림 id. */
    List<Long> reclaimToPending();
}
