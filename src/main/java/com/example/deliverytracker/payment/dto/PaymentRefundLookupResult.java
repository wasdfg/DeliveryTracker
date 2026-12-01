package com.example.deliverytracker.payment.dto;

import com.example.deliverytracker.payment.entity.PaymentLookupStatus;

import java.math.BigDecimal;
import java.util.Objects;

public record PaymentRefundLookupResult(PaymentLookupStatus status, String paymentKey, BigDecimal refundedAmount, String failureReason) {

    public PaymentRefundLookupResult {

        Objects.requireNonNull(status, "환불 조회 상태는 필수입니다.");

        if (status == PaymentLookupStatus.APPROVED || status == PaymentLookupStatus.FAILED) {
            throw new IllegalArgumentException("환불 조회에 사용할 수 없는 상태입니다.");
        }

        if (status == PaymentLookupStatus.REFUNDED) {

            if (paymentKey == null || paymentKey.isBlank()) {
                throw new IllegalArgumentException("결제 키는 필수입니다.");
            }

            if (refundedAmount == null || refundedAmount.signum() < 0) {
                throw new IllegalArgumentException("환불 금액이 올바르지 않습니다.");
            }
        }
    }

    // 환불 성공
    public static PaymentRefundLookupResult refunded(String paymentKey, BigDecimal refundedAmount) {

        return new PaymentRefundLookupResult(PaymentLookupStatus.REFUNDED, paymentKey, refundedAmount, null);
    }

    // 환불되지 않은 상태가 최종 확인됨
    public static PaymentRefundLookupResult notRefunded(String paymentKey, String reason) {

        return new PaymentRefundLookupResult(PaymentLookupStatus.NOT_REFUNDED, paymentKey, null, reason);
    }

    // 환불 처리 중
    public static PaymentRefundLookupResult pending(String paymentKey) {

        return new PaymentRefundLookupResult(PaymentLookupStatus.PENDING, paymentKey, null, null);
    }

    // 환불 결과 불확실
    public static PaymentRefundLookupResult unknown(String paymentKey, String reason) {

        return new PaymentRefundLookupResult(PaymentLookupStatus.UNKNOWN, paymentKey, null, reason);
    }
}