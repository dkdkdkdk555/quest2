package com.example.notification.dispatch;

import com.example.notification.vendor.VendorClient;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * 등록된 발송기(이번 구현에서는 SMS)마다 디스패처를 띄우고 내린다.
 * SmartLifecycle이라 빈 소멸(DataSource 종료) 전에 멈춘다: 집기 중단 → 진행 중 발송 대기 (PRD 6.6).
 */
@Profile("!fake-vendor")
@ConditionalOnProperty(prefix = "notification.dispatch", name = "enabled", havingValue = "true")
@Component
public class DispatcherLifecycle implements SmartLifecycle {

    private final ChannelDispatcherFactory factory;
    private final List<VendorClient> vendorClients;
    private final ServerId serverId;
    private final List<ChannelDispatcher> dispatchers = new ArrayList<>();
    private volatile boolean running;

    public DispatcherLifecycle(ChannelDispatcherFactory factory, List<VendorClient> vendorClients, ServerId serverId) {
        this.factory = factory;
        this.vendorClients = vendorClients;
        this.serverId = serverId;
    }

    @Override
    public synchronized void start() {
        for (VendorClient vendorClient : vendorClients) {
            if (factory.supports(vendorClient)) {
                ChannelDispatcher dispatcher = factory.create(serverId.value(), vendorClient);
                dispatcher.start();
                dispatchers.add(dispatcher);
            }
        }
        running = true;
    }

    @Override
    public synchronized void stop() {
        dispatchers.forEach(ChannelDispatcher::stop);
        dispatchers.clear();
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
