package com.example.deliverytracker.payment.service;

import com.example.deliverytracker.payment.dto.PaymentApprovalLookupResult;
import com.example.deliverytracker.payment.dto.PaymentApprovalResult;
import com.example.deliverytracker.payment.dto.PaymentRefundLookupResult;
import com.example.deliverytracker.payment.dto.PaymentRefundResult;
import com.example.deliverytracker.payment.entity.Payment;

public interface PaymentGateway {

    // 결제 승인 요청
    PaymentApprovalResult approve(Payment payment, String providerPaymentKey);

    // 결제 환불 요청
    PaymentRefundResult refund(Payment payment, String refundReason);

    // PG 승인 결과 조회
    PaymentApprovalLookupResult findApprovalResult(Payment payment);

    // PG 환불 결과 조회
    PaymentRefundLookupResult findRefundResult(Payment payment);
}
