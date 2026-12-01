package com.example.deliverytracker.payment.entity;

public enum PaymentLookupStatus {

    APPROVED,       // 승인 성공
    FAILED,         // 승인 실패 확정
    REFUNDED,       // 환불 성공
    NOT_REFUNDED,   // 환불되지 않은 상태 확정
    PENDING,        // PG 처리 중
    UNKNOWN         // 결과 확인 불가
}