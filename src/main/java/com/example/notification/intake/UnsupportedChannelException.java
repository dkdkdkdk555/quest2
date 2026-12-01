package com.example.notification.intake;

import com.example.notification.domain.Channel;

/** 스키마에는 있지만 이번 구현에서 접수하지 않는 채널 (EMAIL·PUSH). */
public class UnsupportedChannelException extends RuntimeException {

    public UnsupportedChannelException(Channel channel) {
        super("지원하지 않는 채널입니다: " + channel);
    }
}
