package com.example.notification.vendor;

import com.example.notification.domain.Channel;
import java.time.Duration;

/**
 * 채널별 외부 업체 발송기. 이번 구현에서는 SMS만 등록한다 (PRD 2.2).
 * 호출은 트랜잭션 밖에서 하고, 결과는 예외 없이 분류해 돌려준다. 클라이언트 안에서 재시도하지 않는다.
 */
public interface VendorClient {

    Channel channel();

    Classification send(VendorMessage message);

    /** 응답 타임아웃. 종료 시 진행 중인 발송을 이만큼 기다린다 (PRD 6.6). */
    Duration responseTimeout();
}
