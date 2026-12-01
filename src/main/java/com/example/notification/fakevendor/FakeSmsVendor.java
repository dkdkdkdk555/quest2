package com.example.notification.fakevendor;

import java.time.Duration;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * 가짜 SMS 업체의 동작 (PRD 7장).
 *
 * <p>판정 순서: forcedStatus → 난수 한 번으로 [timeoutRate | failureRate | slowRate] 구간 → 나머지 200.
 * 확률 합이 1을 넘으면 앞 구간이 우선한다 (timeoutRate=1이면 모든 요청이 타임아웃).
 *
 * <p>집계는 2xx로 응답한 요청(= 실제 발송)만 수신자별로 센다 (Q3).
 */
@Profile("fake-vendor")
@Component
public class FakeSmsVendor {

    /** 응답 타임아웃 20초보다 긴 지연 (PRD 7.2 고정값). */
    static final Duration TIMEOUT_DELAY = Duration.ofSeconds(25);

    private final AtomicReference<FakeSmsConfig> config = new AtomicReference<>(FakeSmsConfig.defaults());
    private final LongAdder total = new LongAdder();
    private final ConcurrentHashMap<String, LongAdder> byRecipient = new ConcurrentHashMap<>();

    public FakeSmsConfig config() {
        return config.get();
    }

    public FakeSmsConfig replaceConfig(FakeSmsConfig newConfig) {
        FakeSmsConfig applied = newConfig.withDefaults();
        config.set(applied);
        return applied;
    }

    /** 요청 하나를 처리하고 응답할 상태 코드를 돌려준다. 지연이 걸리면 이 스레드에서 기다린다. */
    public Result send(String to) throws InterruptedException {
        FakeSmsConfig current = config.get();

        int status;
        if (current.forcedStatus() != null) {
            status = current.forcedStatus();
        } else {
            double r = ThreadLocalRandom.current().nextDouble();
            double timeoutEnd = current.timeoutRate();
            double failureEnd = timeoutEnd + current.failureRate();
            double slowEnd = failureEnd + current.slowRate();
            if (r < timeoutEnd) {
                Thread.sleep(TIMEOUT_DELAY);
                status = 200;
            } else if (r < failureEnd) {
                status = 503;
            } else if (r < slowEnd) {
                Thread.sleep(current.slowDelayMs());
                status = 200;
            } else {
                status = 200;
            }
        }

        if (status >= 200 && status < 300) {
            total.increment();
            byRecipient.computeIfAbsent(to, k -> new LongAdder()).increment();
            return new Result(status, UUID.randomUUID().toString());
        }
        return new Result(status, null);
    }

    public Stats stats() {
        Map<String, Long> counts = new TreeMap<>();
        byRecipient.forEach((recipient, count) -> counts.put(recipient, count.sum()));
        return new Stats(total.sum(), counts);
    }

    public record Result(int status, String messageId) {
    }

    public record Stats(long total, Map<String, Long> byRecipient) {
    }
}
