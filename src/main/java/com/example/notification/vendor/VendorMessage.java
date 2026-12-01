package com.example.notification.vendor;

/** 업체에 보낼 알림 내용. */
public record VendorMessage(String recipient, String title, String body) {
}
