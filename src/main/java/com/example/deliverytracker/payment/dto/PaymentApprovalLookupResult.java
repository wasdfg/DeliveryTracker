package com.example.deliverytracker.payment.dto;

import com.example.deliverytracker.payment.entity.PaymentLookupStatus;

import java.math.BigDecimal;
import java.util.Objects;

public record PaymentApprovalLookupResult(PaymentLookupStatus status, String paymentKey, String orderId, BigDecimal approvedAmount, String failureReason) {

    public PaymentApprovalLookupResult {

        Objects.requireNonNull(status, "승인 조회 상태는 필수입니다.");

        if (status == PaymentLookupStatus.REFUNDED || status == PaymentLookupStatus.NOT_REFUNDED) {
            throw new IllegalArgumentException("승인 조회에 사용할 수 없는 상태입니다.");
        }

        if (status == PaymentLookupStatus.APPROVED) {

            if (paymentKey == null || paymentKey.isBlank()) {
                throw new IllegalArgumentException("결제 키는 필수입니다.");
            }

            if (orderId == null || orderId.isBlank()) {
                throw new IllegalArgumentException("주문번호는 필수입니다.");
            }

            if (approvedAmount == null || approvedAmount.signum() < 0) {
                throw new IllegalArgumentException("승인 금액이 올바르지 않습니다.");
            }
        }
    }

    // 승인 성공
    public static PaymentApprovalLookupResult approved(String paymentKey, String orderId, BigDecimal approvedAmount) {

        return new PaymentApprovalLookupResult(PaymentLookupStatus.APPROVED, paymentKey, orderId, approvedAmount, null);
    }

    // 승인 실패 확정
    public static PaymentApprovalLookupResult failed(String reason) {

        return new PaymentApprovalLookupResult(PaymentLookupStatus.FAILED, null, null, null, reason);
    }

    // 승인 처리 중
    public static PaymentApprovalLookupResult pending() {

        return new PaymentApprovalLookupResult(PaymentLookupStatus.PENDING, null, null, null, null);
    }

    // 승인 결과 불확실
    public static PaymentApprovalLookupResult unknown(String reason) {

        return new PaymentApprovalLookupResult(PaymentLookupStatus.UNKNOWN, null, null, null, reason);
    }
}
