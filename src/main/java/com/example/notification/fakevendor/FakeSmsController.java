package com.example.notification.fakevendor;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 가짜 SMS 업체 API (PRD 7장). fake-vendor 프로필에서만 뜬다. */
@Profile("fake-vendor")
@RestController
@RequestMapping("/fake-sms")
public class FakeSmsController {

    private final FakeSmsVendor vendor;

    public FakeSmsController(FakeSmsVendor vendor) {
        this.vendor = vendor;
    }

    @PostMapping("/send")
    public ResponseEntity<Map<String, String>> send(@Valid @RequestBody SendRequest request) throws InterruptedException {
        FakeSmsVendor.Result result = vendor.send(request.to());
        if (result.messageId() != null) {
            return ResponseEntity.status(result.status()).body(Map.of("messageId", result.messageId()));
        }
        return ResponseEntity.status(result.status()).build();
    }

    @GetMapping("/config")
    public FakeSmsConfig getConfig() {
        return vendor.config();
    }

    @PutMapping("/config")
    public FakeSmsConfig putConfig(@Valid @RequestBody FakeSmsConfig config) {
        return vendor.replaceConfig(config);
    }

    @GetMapping("/stats")
    public FakeSmsVendor.Stats stats() {
        return vendor.stats();
    }

    public record SendRequest(@NotBlank String to, String text) {
    }
}
