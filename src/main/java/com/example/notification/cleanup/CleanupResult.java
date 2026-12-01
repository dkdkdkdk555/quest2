package com.example.notification.cleanup;

import java.util.List;

/** 정리 작업 결과. 회수한 알림 id. */
public record CleanupResult(List<Long> toUnknown, List<Long> toPending) {
}
