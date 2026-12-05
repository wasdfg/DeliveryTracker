package com.example.deliverytracker.payment.service;

import com.example.deliverytracker.payment.dto.PaymentApprovalLookupResult;
import com.example.deliverytracker.payment.dto.PaymentApprovalResult;
import com.example.deliverytracker.payment.dto.PaymentRefundLookupResult;
import com.example.deliverytracker.payment.dto.PaymentRefundResult;
import com.example.deliverytracker.payment.entity.Payment;
import com.example.deliverytracker.payment.entity.PaymentStatus;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

@Component
@ConditionalOnProperty(
        name = "deliverytracker.payment.provider",
        havingValue = "toss"
)
public class TossPaymentGateway implements PaymentGateway {

    private final RestClient restClient;

    private final String secretKey;

    public TossPaymentGateway(RestClient.Builder builder, @Value("${deliverytracker.payment.toss.base-url:https://api.tosspayments.com/v1}") String baseUrl, @Value("${deliverytracker.payment.toss.secret-key:}") String secretKey) {
        this.restClient = builder.baseUrl(baseUrl).build();

        this.secretKey = secretKey;
    }

    // 인증
    private void setAuthorization(HttpHeaders headers) {

        validateSecretKey();

        headers.setBasicAuth(secretKey, "", StandardCharsets.UTF_8);
    }

    private void validateSecretKey() {

        if (secretKey == null || secretKey.isBlank()) {
            throw new IllegalStateException("토스페이먼츠 Secret Key가 설정되지 않았습니다.");
        }
    }

    // 결제 승인 요청
    @Override
    public PaymentApprovalResult approve(Payment payment, String providerPaymentKey) {

        validateSecretKey();

        if (payment.getStatus() != PaymentStatus.APPROVING) {
            throw new IllegalStateException("결제 승인 요청 상태에서만 승인할 수 있습니다.");
        }

        if (secretKey == null || secretKey.isBlank()) {
            throw new IllegalStateException("토스페이먼츠 Secret Key가 설정되지 않았습니다.");
        }

        if (!Objects.equals(payment.getPaymentKey(), providerPaymentKey)) {
            throw new IllegalArgumentException("결제 요청 키와 저장된 결제 키가 일치하지 않습니다.");
        }

        TossConfirmRequest request = new TossConfirmRequest(providerPaymentKey, payment.getGatewayOrderId(), payment.getAmount());

        TossPaymentResponse response = restClient.post()
                .uri("/payments/confirm")
                .headers(this::setAuthorization)
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .body(TossPaymentResponse.class);

        if (response == null) {
            throw new IllegalStateException("PG 승인 응답이 비어 있습니다.");
        }

        validatePaymentInformation(payment, response, "승인");

        if ("ABORTED".equals(response.status()) || "EXPIRED".equals(response.status())) {

            return PaymentApprovalResult.failed(getFailureMessage(response));
        }

        if (!"DONE".equals(response.status())) {
            throw new IllegalStateException("PG 승인 상태를 확정할 수 없습니다: " + response.status());
        }

        BigDecimal approvedAmount = getTotalAmount(response);

        if (approvedAmount == null) {
            throw new IllegalStateException("PG 승인 금액이 응답에 없습니다.");
        }

        if (approvedAmount.compareTo(payment.getAmount()) != 0) {
            throw new IllegalStateException("PG 승인 금액이 결제 금액과 일치하지 않습니다.");
        }

        return PaymentApprovalResult.approved(response.paymentKey(), response.orderId(), approvedAmount);
    }

    // 결제 환불 요청
    @Override
    public PaymentRefundResult refund(Payment payment, String refundReason) {

        validateSecretKey();

        if (payment.getStatus() != PaymentStatus.REFUNDING) {
            throw new IllegalStateException("환불 요청 상태에서만 환불할 수 있습니다.");
        }

        if (payment.getPaymentKey() == null || payment.getPaymentKey().isBlank()) {

            throw new IllegalStateException("환불할 결제 키가 없습니다.");
        }

        if (refundReason == null || refundReason.isBlank() || refundReason.length() > 200) {

            throw new IllegalArgumentException("환불 사유는 1~200자로 입력해야 합니다.");
        }

        TossCancelRequest request = new TossCancelRequest(refundReason);

        TossPaymentResponse response = restClient.post()
                .uri("/payments/{paymentKey}/cancel", payment.getPaymentKey())
                .headers(this::setAuthorization)
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .body(TossPaymentResponse.class);

        if (response == null) {
            throw new IllegalStateException("PG 환불 응답이 비어 있습니다.");
        }

        validatePaymentInformation(payment, response, "환불");

        if (!"CANCELED".equals(response.status())) {
            throw new IllegalStateException("PG 전액 환불이 완료되지 않았습니다. 현재 상태: " + response.status());
        }

        String virtualRefundStatus = getVirtualAccountRefundStatus(response);

        if (virtualRefundStatus != null && !"COMPLETED".equals(virtualRefundStatus)) {

            throw new IllegalStateException("가상계좌 환불이 최종 완료되지 않았습니다: " + virtualRefundStatus);
        }

        CancelSummary summary = getCancelSummary(response);

        if (summary.pending() || summary.unknown()) {
            throw new IllegalStateException("PG 환불 내역의 최종 상태를 확인할 수 없습니다.");
        }

        if (summary.amount().compareTo(payment.getAmount()) != 0) {
            throw new IllegalStateException("PG 환불 금액이 결제 금액과 일치하지 않습니다.");
        }

        return PaymentRefundResult.refunded(response.paymentKey(), summary.amount());
    }

    // 결제 승인 결과 조회
    @Override
    public PaymentApprovalLookupResult findApprovalResult(Payment payment) {

        if (payment.getPaymentKey() == null || payment.getPaymentKey().isBlank()) {

            return PaymentApprovalLookupResult.unknown("PG 결제 키가 존재하지 않습니다.");
        }

        TossPaymentResponse response = findPayment(payment.getPaymentKey());

        if (response == null) {
            return PaymentApprovalLookupResult.unknown("PG 승인 내역을 찾을 수 없습니다.");
        }

        if (!Objects.equals(payment.getPaymentKey(), response.paymentKey())) {
            return PaymentApprovalLookupResult.unknown("PG 결제 키가 일치하지 않습니다.");
        }

        if (!Objects.equals(payment.getGatewayOrderId(), response.orderId())) {
            return PaymentApprovalLookupResult.unknown("PG 주문번호가 일치하지 않습니다.");
        }

        String status = response.status();

        if (status == null) {
            return PaymentApprovalLookupResult.unknown("PG 승인 상태가 존재하지 않습니다.");
        }

        return switch (status) {

            case "DONE" -> {
                BigDecimal approvedAmount = getTotalAmount(response);

                if (approvedAmount == null || approvedAmount.compareTo(payment.getAmount()) != 0) {

                    yield PaymentApprovalLookupResult.unknown("PG 승인 금액이 결제 금액과 일치하지 않습니다.");
                }

                yield PaymentApprovalLookupResult.approved(response.paymentKey(), response.orderId(), approvedAmount);
            }

            case "ABORTED", "EXPIRED" ->

                    PaymentApprovalLookupResult.failed(getFailureMessage(response));

            case "READY", "IN_PROGRESS", "WAITING_FOR_DEPOSIT" ->

                    PaymentApprovalLookupResult.pending();

            case "CANCELED", "PARTIAL_CANCELED" ->

                    PaymentApprovalLookupResult.unknown("이미 취소된 결제입니다. 별도 확인이 필요합니다.");

            default -> PaymentApprovalLookupResult.unknown("알 수 없는 PG 승인 상태입니다: " + status);
        };
    }

    // 결제 환불 결과 조회
    @Override
    public PaymentRefundLookupResult findRefundResult(Payment payment) {

        if (payment.getPaymentKey() == null || payment.getPaymentKey().isBlank()) {

            return PaymentRefundLookupResult.unknown(null, "PG 결제 키가 존재하지 않습니다.");
        }

        TossPaymentResponse response = findPayment(payment.getPaymentKey());

        if (response == null) {
            return PaymentRefundLookupResult.unknown(payment.getPaymentKey(), "PG 결제 내역을 찾을 수 없습니다.");
        }

        if (!Objects.equals(payment.getPaymentKey(), response.paymentKey())) {
            return PaymentRefundLookupResult.unknown(payment.getPaymentKey(), "PG 결제 키가 일치하지 않습니다.");
        }

        if (!Objects.equals(payment.getGatewayOrderId(), response.orderId())) {
            return PaymentRefundLookupResult.unknown(payment.getPaymentKey(), "PG 주문번호가 일치하지 않습니다.");
        }

        BigDecimal totalAmount = getTotalAmount(response);

        if (totalAmount == null || totalAmount.compareTo(payment.getAmount()) != 0) {

            return PaymentRefundLookupResult.unknown(payment.getPaymentKey(), "PG 결제 금액이 일치하지 않습니다.");
        }

        String status = response.status();

        if (status == null) {
            return PaymentRefundLookupResult.unknown(payment.getPaymentKey(), "PG 환불 상태가 존재하지 않습니다.");
        }

        String virtualRefundStatus = getVirtualAccountRefundStatus(response);

        if ("PENDING".equals(virtualRefundStatus)) {
            return PaymentRefundLookupResult.pending(payment.getPaymentKey());
        }

        if ("FAILED".equals(virtualRefundStatus) || "PARTIAL_FAILED".equals(virtualRefundStatus)) {

            return PaymentRefundLookupResult.unknown(payment.getPaymentKey(), "가상계좌 환불 지급에 실패했습니다.");
        }

        CancelSummary summary = getCancelSummary(response);

        if (summary.unknown()) {
            return PaymentRefundLookupResult.unknown(payment.getPaymentKey(), "PG 취소 내역을 확인할 수 없습니다.");
        }

        if (summary.pending()) {
            return PaymentRefundLookupResult.pending(payment.getPaymentKey());
        }

        if ("CANCELED".equals(status) && summary.amount().compareTo(payment.getAmount()) == 0) {

            if (virtualRefundStatus != null && !"COMPLETED".equals(virtualRefundStatus)) {

                return PaymentRefundLookupResult.unknown(payment.getPaymentKey(), "가상계좌 환불 완료 여부를 확인할 수 없습니다.");
            }

            return PaymentRefundLookupResult.refunded(payment.getPaymentKey(), summary.amount());
        }

        if ("PARTIAL_CANCELED".equals(status)) {
            return PaymentRefundLookupResult.unknown(payment.getPaymentKey(), "부분 환불 상태입니다. 별도 확인이 필요합니다.");
        }

        if ("DONE".equals(status) && summary.amount().compareTo(BigDecimal.ZERO) == 0 && !summary.hasCancelHistory()) {

            return PaymentRefundLookupResult.notRefunded(payment.getPaymentKey(), "PG 환불 내역이 없습니다.");
        }

        if (summary.amount().compareTo(BigDecimal.ZERO) > 0 && summary.amount().compareTo(payment.getAmount()) < 0) {

            return PaymentRefundLookupResult.unknown(payment.getPaymentKey(), "전체 환불이 완료되지 않았습니다.");
        }

        return PaymentRefundLookupResult.unknown(payment.getPaymentKey(), "PG 환불 상태를 확정할 수 없습니다: " + status);
    }

    // PG 결제 조회 공통 메서드
    private TossPaymentResponse findPayment(String paymentKey) {

        try {
            return restClient.get()
                    .uri("/payments/{paymentKey}", paymentKey)
                    .headers(this::setAuthorization)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(TossPaymentResponse.class);

        } catch (RestClientResponseException e) {

            if (e.getStatusCode().value() == 404) {
                return null;
            }

            throw e;
        }
    }

    private void validatePaymentInformation(Payment payment, TossPaymentResponse response, String operation) {

        if (!Objects.equals(payment.getPaymentKey(), response.paymentKey())) {
            throw new IllegalStateException("PG " + operation + " 응답의 결제 키가 일치하지 않습니다.");
        }

        if (!Objects.equals(payment.getGatewayOrderId(), response.orderId())) {
            throw new IllegalStateException("PG " + operation + " 응답의 주문번호가 일치하지 않습니다.");
        }

        BigDecimal totalAmount = getTotalAmount(response);

        if (totalAmount == null || totalAmount.compareTo(payment.getAmount()) != 0) {

            throw new IllegalStateException("PG " + operation + " 금액이 결제 금액과 일치하지 않습니다.");
        }
    }

    private BigDecimal getTotalAmount(TossPaymentResponse response) {

        if (response.totalAmount() == null) {
            return null;
        }

        return BigDecimal.valueOf(response.totalAmount());
    }


    private String getFailureMessage(TossPaymentResponse response) {

        if (response.failure() != null && response.failure().message() != null) {

            return response.failure().message();
        }

        return "토스페이먼츠에서 결제 실패가 확인되었습니다.";
    }

    // 취소 내역 합계
    private CancelSummary getCancelSummary(TossPaymentResponse response) {

        if (response.cancels() == null) {
            return new CancelSummary(BigDecimal.ZERO, false, false, false);
        }

        BigDecimal totalCanceledAmount = BigDecimal.ZERO;

        boolean pending = false;

        boolean unknown = false;

        for (TossCancel cancel : response.cancels()) {

            if (cancel == null || cancel.cancelStatus() == null) {
                unknown = true;
                continue;
            }

            if ("DONE".equals(cancel.cancelStatus())) {

                if (cancel.cancelAmount() == null || cancel.cancelAmount() < 0) {
                    unknown = true;

                    continue;
                }

                totalCanceledAmount = totalCanceledAmount.add(BigDecimal.valueOf(cancel.cancelAmount()));

            } else if ("PENDING".equals(cancel.cancelStatus()) || "IN_PROGRESS".equals(cancel.cancelStatus()) || "CANCEL_REQUESTED".equals(cancel.cancelStatus())) {

                pending = true;

            } else {

                unknown = true;
            }
        }

        return new CancelSummary(totalCanceledAmount, pending, unknown, !response.cancels().isEmpty());
    }


    private String getVirtualAccountRefundStatus(TossPaymentResponse response) {

        if (response.virtualAccount() == null) {
            return null;
        }

        return response.virtualAccount().refundStatus();
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record TossConfirmRequest(String paymentKey, String orderId, BigDecimal amount) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record TossCancelRequest(String cancelReason) {

    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record TossPaymentResponse(String paymentKey, String orderId, Long totalAmount, String status,
            TossFailure failure, TossVirtualAccount virtualAccount, java.util.List<TossCancel> cancels) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record TossFailure(String code, String message) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record TossVirtualAccount(String refundStatus) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record TossCancel(Long cancelAmount, String cancelStatus) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record CancelSummary(BigDecimal amount, boolean pending, boolean unknown, boolean hasCancelHistory) {
    }
}
