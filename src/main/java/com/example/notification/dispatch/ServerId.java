package com.example.notification.dispatch;

import java.net.InetAddress;
import java.net.UnknownHostException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 서버 ID. 환경변수 SERVER_ID, 없으면 호스트명 (PRD 6.1). 집기의 locked_by와 로그에 쓴다. */
@Component
public class ServerId {

    private final String value;

    public ServerId(@Value("${notification.server-id:}") String configured) {
        this.value = configured == null || configured.isBlank() ? hostName() : configured;
    }

    public String value() {
        return value;
    }

    private static String hostName() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (UnknownHostException e) {
            return "unknown-host";
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
