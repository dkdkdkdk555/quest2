package com.example.notification.dispatch;

import com.example.notification.domain.Channel;
import com.example.notification.mapper.DispatchMapper;
import com.example.notification.mapper.PickedNotification;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 채널 디스패처 (PRD 6.2). 채널마다 1개, 모든 서버에서 실행한다.
 *
 * <ol>
 *   <li>n = 발송 스레드의 빈 개수. 0이면 쉰다</li>
 *   <li>① 집기 n건 (한 트랜잭션, 바로 커밋)</li>
 *   <li>집힌 건을 발송 스레드에 하나씩 넘긴다. n보다 적게 집혔으면 쉬고, n건이면 바로 다시 집는다</li>
 * </ol>
 *
 * 발송 풀은 대기열이 없다 (SynchronousQueue). 집은 건이 줄을 서면 그동안 리스가 흐르기 때문이다.
 * 빈 개수는 Semaphore로 관리하며, 획득은 이 디스패처 스레드 하나만 하므로 확인과 획득 사이에 줄지 않는다.
 */
public class ChannelDispatcher {

    private static final Logger log = LoggerFactory.getLogger(ChannelDispatcher.class);

    private final String serverId;
    private final Channel channel;
    private final int threads;
    private final DispatchMapper dispatchMapper;
    private final SendWorker worker;
    private final Duration pollInterval;
    private final long leaseSeconds;
    private final Duration shutdownWait;

    private final Semaphore permits;
    private final AtomicLong pickedTotal = new AtomicLong();
    private final CountDownLatch stopSignal = new CountDownLatch(1);

    private volatile boolean running;
    private ThreadPoolExecutor executor;
    private Thread loopThread;

    ChannelDispatcher(String serverId, Channel channel, int threads, DispatchMapper dispatchMapper, SendWorker worker,
                      Duration pollInterval, long leaseSeconds, Duration shutdownWait) {
        this.serverId = serverId;
        this.channel = channel;
        this.threads = threads;
        this.dispatchMapper = dispatchMapper;
        this.worker = worker;
        this.pollInterval = pollInterval;
        this.leaseSeconds = leaseSeconds;
        this.shutdownWait = shutdownWait;
        this.permits = new Semaphore(threads);
    }

    public synchronized void start() {
        if (running || stopSignal.getCount() == 0) {
            return;
        }
        executor = new ThreadPoolExecutor(threads, threads, 0, TimeUnit.MILLISECONDS,
                new SynchronousQueue<>(), namedThreads("send-" + channel + "-" + serverId + "-"),
                ChannelDispatcher::handOffWhenThreadReturns);
        running = true;
        loopThread = new Thread(this::loop, "dispatcher-" + channel + "-" + serverId);
        loopThread.start();
        log.info("[serverId={}] {} 디스패처 시작 (발송 스레드 {}개)", serverId, channel, threads);
    }

    /**
     * 종료 (PRD 6.6). 더 집지 않고, 진행 중인 발송은 응답 타임아웃까지 기다린다.
     * 그 안에 못 끝낸 건은 리스 만료 후 정리 작업이 회수한다.
     */
    public synchronized void stop() {
        if (!running) {
            return;
        }
        running = false;
        stopSignal.countDown();
        try {
            loopThread.join(shutdownWait.toMillis());
            executor.shutdown();
            if (!executor.awaitTermination(shutdownWait.toMillis(), TimeUnit.MILLISECONDS)) {
                log.warn("[serverId={}] {} 응답 타임아웃({}) 안에 끝나지 않은 발송 {}건 — 리스 만료 후 정리 작업이 회수",
                        serverId, channel, shutdownWait, executor.getActiveCount());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        log.info("[serverId={}] {} 디스패처 종료 (집은 건수 누계 {})", serverId, channel, pickedTotal.get());
    }

    /** 이 디스패처가 집은 건수 누계 (로그·검증용). */
    public long pickedTotal() {
        return pickedTotal.get();
    }

    public String serverId() {
        return serverId;
    }

    private void loop() {
        while (running) {
            int free = permits.availablePermits();
            int picked = 0;
            if (free > 0) {
                try {
                    picked = dispatchOnce(free);
                } catch (RuntimeException e) {
                    log.error("[serverId={}] {} 집기 실패", serverId, channel, e);
                }
            }
            if (picked < free || free == 0) {
                pause();
            }
        }
    }

    private int dispatchOnce(int free) {
        List<PickedNotification> picked = dispatchMapper.pick(channel, serverId, leaseSeconds, free);
        if (picked.isEmpty()) {
            return 0;
        }
        pickedTotal.addAndGet(picked.size());
        log.info("[serverId={}] {} 집기 {}건 ids={}", serverId, channel, picked.size(),
                picked.stream().map(PickedNotification::id).toList());

        permits.acquireUninterruptibly(picked.size());
        for (PickedNotification notification : picked) {
            try {
                executor.execute(() -> {
                    try {
                        worker.process(notification);
                    } finally {
                        permits.release();
                    }
                });
            } catch (RejectedExecutionException e) {
                permits.release();
                log.warn("[serverId={}] id={} 종료 중이라 발송하지 못함 — 리스 만료 후 정리 작업이 회수",
                        serverId, notification.id());
            }
        }
        return picked.size();
    }

    private void pause() {
        try {
            stopSignal.await(pollInterval.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            running = false;
        }
    }

    /**
     * 워커가 Semaphore를 반납한 직후 스레드가 풀로 돌아가기 전에 넘기면 SynchronousQueue가 거절한다.
     * Semaphore가 빈 스레드를 보장하므로 곧 받아갈 스레드를 기다려 넘긴다 (대기열은 여전히 없다).
     */
    private static void handOffWhenThreadReturns(Runnable task, ThreadPoolExecutor executor) {
        if (executor.isShutdown()) {
            throw new RejectedExecutionException("발송 풀이 종료됨");
        }
        try {
            executor.getQueue().put(task);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RejectedExecutionException(e);
        }
    }

    private static java.util.concurrent.ThreadFactory namedThreads(String prefix) {
        AtomicInteger sequence = new AtomicInteger();
        return runnable -> new Thread(runnable, prefix + sequence.incrementAndGet());
    }
}
