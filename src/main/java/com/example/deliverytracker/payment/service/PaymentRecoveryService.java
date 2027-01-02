package com.example.deliverytracker.payment.service;

import com.example.deliverytracker.order.service.OrderCancellationService;
import com.example.deliverytracker.payment.dto.PaymentApprovalLookupResult;
import com.example.deliverytracker.payment.dto.PaymentRefundLookupResult;
import com.example.deliverytracker.payment.entity.Payment;
import com.example.deliverytracker.payment.entity.PaymentStatus;
import com.example.deliverytracker.payment.repository.PaymentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Service
@RequiredArgsConstructor
@Slf4j
public class PaymentRecoveryService {

    private final PaymentRepository paymentRepository;

    private final PaymentGateway paymentGateway;

    private final PaymentTransactionService paymentTransactionService;

    private final OrderCancellationService orderCancellationService;

    @Value("${deliverytracker.payment.recovery.delay-seconds:60}")
    private long recoveryDelaySeconds;

    @Value("${deliverytracker.payment.recovery.page-size:100}")
    private int pageSize;


    // 전체 복구 작업
    public void recoverStalePayments() {

        LocalDateTime cutoff = LocalDateTime.now().minusSeconds(recoveryDelaySeconds);

        List<Long> paymentIds = findRecoveryTargetIds(cutoff);

        if (paymentIds.isEmpty()) {
            log.debug("결제 복구 대상이 없습니다.");
            return;
        }

        log.info("결제 복구 대상 조회: {}건", paymentIds.size());

        int successCount = 0;

        int skippedCount = 0;

        int errorCount = 0;

        for (Long paymentId : paymentIds) {

            try {
                boolean recovered = recoverPayment(paymentId);

                if (recovered) {
                    successCount++;
                } else {
                    skippedCount++;
                }

            } catch (Exception e) {

                errorCount++;

                log.error("결제 복구 중 오류 발생. paymentId={}", paymentId, e);
            }
        }

        log.info("결제 복구 작업 완료. 전체={}, 복구={}, 보류={}, 오류={}", paymentIds.size(), successCount, skippedCount, errorCount);
    }


    // 복구 대상 조회
    private List<Long> findRecoveryTargetIds(LocalDateTime cutoff) {

        List<Long> paymentIds = new ArrayList<>();

        List<PaymentStatus> recoveryStatuses = List.of(PaymentStatus.APPROVING, PaymentStatus.APPROVAL_UNKNOWN, PaymentStatus.REFUNDING, PaymentStatus.REFUND_UNKNOWN);

        int pageNumber = 0;

        Page<Payment> page;

        do {

            page = paymentRepository.findByStatusInAndUpdatedAtBeforeOrderByUpdatedAtAscIdAsc(recoveryStatuses, cutoff, PageRequest.of(pageNumber, pageSize));

            page.getContent().stream()
                    .map(Payment::getId)
                    .forEach(paymentIds::add);

            pageNumber++;

        } while (page.hasNext());

        return paymentIds;
    }


    // 개별 결제 복구
    private boolean recoverPayment(Long paymentId) {

        Payment payment = paymentRepository.findById(paymentId).orElse(null);

        if (payment == null) {
            return false;
        }

        return switch (payment.getStatus()) {

            case APPROVING, APPROVAL_UNKNOWN ->
                    recoverApproval(payment);

            case REFUNDING, REFUND_UNKNOWN ->
                    recoverRefund(payment);

            default -> false;
        };
    }

    // 승인 결과 복구
    private boolean recoverApproval(Payment payment) {

        PaymentApprovalLookupResult result = paymentGateway.findApprovalResult(payment);

        if (result == null) {
            log.warn("PG 승인 조회 결과가 없습니다. paymentId={}", payment.getId());

            return false;
        }

        switch (result.status()) {

            case APPROVED -> {

                paymentTransactionService.completeApprovalFromRecovery(payment.getId(), result);

                log.info("결제 승인 복구 완료. paymentId={}", payment.getId());

                return true;
            }

            case FAILED -> {

                paymentTransactionService.failApprovalFromRecovery(payment.getId(), result.failureReason());

                log.info("결제 실패 복구 완료. paymentId={}", payment.getId());

                return true;
            }

            case PENDING -> {

                log.debug("PG 승인 처리 중. paymentId={}", payment.getId());

                return false;
            }

            case UNKNOWN -> {

                log.warn("PG 승인 결과 불확실. paymentId={}, reason={}", payment.getId(), result.failureReason());

                return false;
            }

            default -> {

                log.warn("잘못된 승인 조회 결과입니다. paymentId={}, status={}", payment.getId(), result.status());

                return false;
            }
        }
    }

    // 환불 결과 복구
    private boolean recoverRefund(Payment payment) {

        PaymentRefundLookupResult result = paymentGateway.findRefundResult(payment);

        if (result == null) {
            log.warn("PG 환불 조회 결과가 없습니다. paymentId={}", payment.getId());

            return false;
        }

        Long orderId = paymentRepository.findOrderIdByPaymentId(payment.getId()).orElseThrow(() -> new IllegalStateException("결제에 연결된 주문을 찾을 수 없습니다."));

        switch (result.status()) {

            case REFUNDED -> {

                orderCancellationService.completeCancellationFromRecovery(payment.getId(), orderId, result);

                log.info("결제 환불 복구 완료. paymentId={}", payment.getId());

                return true;
            }

            case NOT_REFUNDED -> {

                paymentTransactionService.failRefundFromRecovery(payment.getId(), orderId, result.failureReason());

                log.info("환불 실패 복구 완료. paymentId={}", payment.getId());

                return true;
            }

            case PENDING -> {

                log.debug("PG 환불 처리 중. paymentId={}", payment.getId());

                return false;
            }

            case UNKNOWN -> {

                log.warn("PG 환불 결과 불확실. paymentId={}, reason={}", payment.getId(), result.failureReason());

                return false;
            }

            default -> {

                log.warn("잘못된 환불 조회 결과입니다. paymentId={}, status={}", payment.getId(), result.status());

                return false;
            }
        }
    }
}