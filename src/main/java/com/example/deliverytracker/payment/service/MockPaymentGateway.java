package com.example.deliverytracker.payment.service;


import com.example.deliverytracker.payment.dto.PaymentApprovalLookupResult;
import com.example.deliverytracker.payment.dto.PaymentApprovalResult;
import com.example.deliverytracker.payment.dto.PaymentRefundLookupResult;
import com.example.deliverytracker.payment.dto.PaymentRefundResult;
import com.example.deliverytracker.payment.entity.Payment;
import com.example.deliverytracker.payment.entity.PaymentStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

@Component
@ConditionalOnProperty(
        name = "deliverytracker.payment.provider",
        havingValue = "mock",
        matchIfMissing = true
)
public class MockPaymentGateway implements PaymentGateway{

    private final boolean simulateFailure;

    boolean simulateRefundFailure;

    private final boolean simulateApprovalResponseTimeout;

    private final boolean simulateRefundResponseTimeout;

    // Mock PG 승인 결과 저장
    // Key: gatewayOrderId
    private final ConcurrentMap<String, PaymentApprovalResult> approvalResults =
            new ConcurrentHashMap<>();

    // Mock PG 환불 결과 저장
    // Key: paymentKey
    private final ConcurrentMap<String, PaymentRefundResult> refundResults =
            new ConcurrentHashMap<>();


    public MockPaymentGateway(
            @Value("${deliverytracker.payment.mock.fail:false}")
            boolean simulateFailure,

            @Value("${deliverytracker.payment.mock.refund-fail:false}")
            boolean simulateRefundFailure,

            @Value("${deliverytracker.payment.mock.approval-response-timeout:false}")
            boolean simulateApprovalResponseTimeout,

            @Value("${deliverytracker.payment.mock.refund-response-timeout:false}")
            boolean simulateRefundResponseTimeout
    ) {

        this.simulateFailure = simulateFailure;
        this.simulateRefundFailure = simulateRefundFailure;
        this.simulateApprovalResponseTimeout = simulateApprovalResponseTimeout;
        this.simulateRefundResponseTimeout = simulateRefundResponseTimeout;
    }

    // 결제 승인
    @Override
    public PaymentApprovalResult approve(Payment payment, String providerPaymentKey) {

        if (payment.getStatus() != PaymentStatus.APPROVING) {
            throw new IllegalStateException("결제 승인 요청 상태에서만 승인할 수 있습니다.");
        }

        if (providerPaymentKey == null || providerPaymentKey.isBlank()) {
            throw new IllegalArgumentException("결제 키는 필수입니다.");
        }

        if (!providerPaymentKey.equals(payment.getPaymentKey())) {
            throw new IllegalArgumentException("요청한 결제 키가 일치하지 않습니다.");
        }

        String gatewayOrderId = payment.getGatewayOrderId();

        PaymentApprovalResult existingResult = approvalResults.get(gatewayOrderId);

        if (existingResult != null) {
            return existingResult;
        }

        PaymentApprovalResult result;

        if (simulateFailure) {

            result = PaymentApprovalResult.failed("Mock 결제 승인에 실패했습니다.");

        } else {

            result = PaymentApprovalResult.approved(providerPaymentKey, gatewayOrderId, payment.getAmount());
        }

        PaymentApprovalResult previousResult = approvalResults.putIfAbsent(gatewayOrderId, result);

        if (previousResult != null) {
            return previousResult;
        }

        if (simulateApprovalResponseTimeout && result.success()) {
            throw new ResourceAccessException("Mock PG 승인 성공 후 응답이 유실되었습니다.");
        }

        return result;
    }

    // 결제 환불
    @Override
    public PaymentRefundResult refund(Payment payment, String refundReason) {

        if (payment.getStatus() != PaymentStatus.REFUNDING) {
            throw new IllegalStateException("환불 요청 상태에서만 환불할 수 있습니다.");
        }

        String paymentKey = payment.getPaymentKey();

        if (paymentKey == null || paymentKey.isBlank()) {
            throw new IllegalArgumentException("결제 키는 필수입니다.");
        }

        PaymentRefundResult existingResult = refundResults.get(paymentKey);

        if (existingResult != null) {
            return existingResult;
        }

        PaymentRefundResult result;

        if (simulateRefundFailure) {

            result = PaymentRefundResult.failed("Mock 환불 처리에 실패했습니다.");

        } else {
            result = PaymentRefundResult.refunded(paymentKey, payment.getAmount());
        }

        PaymentRefundResult previousResult = refundResults.putIfAbsent(paymentKey, result);

        if (previousResult != null) {
            return previousResult;
        }

        if (simulateRefundResponseTimeout && result.success()) {
            throw new ResourceAccessException("Mock PG 환불 성공 후 응답이 유실되었습니다.");
        }

        return result;
    }

    // 승인 결과 조회
    @Override
    public PaymentApprovalLookupResult findApprovalResult(Payment payment) {

        PaymentApprovalResult result = approvalResults.get(payment.getGatewayOrderId());

        if (result == null) {
            return PaymentApprovalLookupResult.unknown("Mock PG 승인 내역을 찾을 수 없습니다.");
        }

        if (result.success()) {
            return PaymentApprovalLookupResult.approved(result.paymentKey(), result.orderId(), result.approvedAmount());
        }

        return PaymentApprovalLookupResult.failed(result.failureReason());
    }

    // 환불 결과 조회
    @Override
    public PaymentRefundLookupResult findRefundResult(Payment payment) {

        PaymentRefundResult result = refundResults.get(payment.getPaymentKey());

        if (result == null) {
            return PaymentRefundLookupResult.unknown(payment.getPaymentKey(), "Mock PG 환불 내역을 찾을 수 없습니다.");
        }

        if (result.success()) {
            return PaymentRefundLookupResult.refunded(result.paymentKey(), result.refundedAmount());
        }

        return PaymentRefundLookupResult.notRefunded(payment.getPaymentKey(), result.failureReason());
    }

}
