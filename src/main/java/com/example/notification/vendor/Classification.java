package com.example.notification.vendor;

import com.example.notification.domain.AttemptResult;

/** 업체 응답 분류 결과 (PRD 6.4). 다음 상태는 시도 횟수가 필요하므로 재시도 정책이 정한다. */
public record Classification(AttemptResult result, String errorCode) {

    static Classification of(AttemptResult result, String errorCode) {
        return new Classification(result, errorCode);
    }
}
