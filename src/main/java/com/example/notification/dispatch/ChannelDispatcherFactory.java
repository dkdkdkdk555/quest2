package com.example.notification.dispatch;

import com.example.notification.mapper.DispatchMapper;
import com.example.notification.vendor.VendorClient;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** 채널 디스패처를 만든다. 서버 ID를 받으므로 테스트(T4)에서 서버 2대를 흉내 낼 수 있다. */
@Profile("!fake-vendor")
@Component
public class ChannelDispatcherFactory {

    private final DispatchMapper dispatchMapper;
    private final DeliveryRecorder recorder;
    private final RetryPolicy retryPolicy;
    private final DispatchProperties properties;

    public ChannelDispatcherFactory(DispatchMapper dispatchMapper, DeliveryRecorder recorder,
                                    RetryPolicy retryPolicy, DispatchProperties properties) {
        this.dispatchMapper = dispatchMapper;
        this.recorder = recorder;
        this.retryPolicy = retryPolicy;
        this.properties = properties;
    }

    public boolean supports(VendorClient vendorClient) {
        return properties.threads().containsKey(vendorClient.channel());
    }

    public ChannelDispatcher create(String serverId, VendorClient vendorClient) {
        int threads = properties.threads().get(vendorClient.channel());
        return new ChannelDispatcher(serverId, vendorClient.channel(), threads, dispatchMapper,
                new SendWorker(serverId, vendorClient, recorder, retryPolicy),
                properties.pollInterval(), properties.lease().toSeconds(), vendorClient.responseTimeout());
    }
}
