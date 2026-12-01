package com.example.notification.mapper;

import com.example.notification.domain.AttemptResult;
import java.time.OffsetDateTime;

/** 조회용 시도 이력 행. SELECT 컬럼 순서와 생성자 인자 순서가 같아야 한다. */
public record AttemptRow(
        int attemptNo,
        OffsetDateTime startedAt,
        OffsetDateTime finishedAt,
        AttemptResult result,
        String errorCode) {
}
