package com.example.notification.api;

import com.example.notification.intake.AcceptResult;
import com.example.notification.intake.IntakeService;
import com.example.notification.mapper.NewNotification;
import com.example.notification.mapper.NotificationMapper;
import com.example.notification.mapper.NotificationRow;
import jakarta.validation.Valid;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 발송 요청 접수·상태 조회 API (PRD 5장). */
@Profile("!fake-vendor")
@RestController
@RequestMapping("/notifications")
public class NotificationController {

    static final String CLIENT_ID_HEADER = "X-Client-Id";
    static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";

    private static final int CLIENT_ID_MAX_LENGTH = 50;
    private static final int IDEMPOTENCY_KEY_MAX_LENGTH = 200;

    private final IntakeService intakeService;
    private final NotificationMapper notificationMapper;

    public NotificationController(IntakeService intakeService, NotificationMapper notificationMapper) {
        this.intakeService = intakeService;
        this.notificationMapper = notificationMapper;
    }

    /** 새 접수와 중복 접수 모두 202 (PRD 5.1). */
    @PostMapping
    public ResponseEntity<AcceptResponse> accept(
            @RequestHeader(CLIENT_ID_HEADER) String clientId,
            @RequestHeader(IDEMPOTENCY_KEY_HEADER) String idempotencyKey,
            @Valid @RequestBody CreateNotificationRequest request) {
        requireLength(CLIENT_ID_HEADER, clientId, CLIENT_ID_MAX_LENGTH);
        requireLength(IDEMPOTENCY_KEY_HEADER, idempotencyKey, IDEMPOTENCY_KEY_MAX_LENGTH);

        AcceptResult result = intakeService.accept(new NewNotification(
                clientId, idempotencyKey, request.channel(), request.recipient(),
                request.title(), request.body(), request.scheduledAt()));

        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(new AcceptResponse(result.id(), result.status(), result.duplicate()));
    }

    /** 접수한 호출 서비스만 조회한다. 다른 X-Client-Id면 존재 여부를 노출하지 않고 404 (PRD 5.2). */
    @GetMapping("/{id}")
    public NotificationResponse get(
            @RequestHeader(CLIENT_ID_HEADER) String clientId,
            @PathVariable long id) {
        requireLength(CLIENT_ID_HEADER, clientId, CLIENT_ID_MAX_LENGTH);

        NotificationRow row = notificationMapper.findById(id, clientId);
        if (row == null) {
            throw ApiException.notFound();
        }
        return NotificationResponse.of(row, notificationMapper.findAttempts(id));
    }

    private static void requireLength(String header, String value, int maxLength) {
        if (value.isEmpty() || value.length() > maxLength) {
            throw ApiException.invalidRequest(header + " 헤더는 1~" + maxLength + "자여야 합니다.");
        }
    }
}
