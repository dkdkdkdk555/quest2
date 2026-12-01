package com.example.notification.domain;

/** 채널. db_schema.sql의 chk_notification_channel과 같은 값. 이번 구현에서 접수·발송하는 채널은 SMS뿐이다. */
public enum Channel {
    EMAIL, SMS, PUSH
}
