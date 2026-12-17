package com.example.deliverytracker.payment.service;

import com.example.deliverytracker.coupon.entity.UserCoupon;
import com.example.deliverytracker.coupon.service.CouponService;
import com.example.deliverytracker.order.dto.OrderCreateRequest;
import com.example.deliverytracker.order.entity.Order;
import com.example.deliverytracker.order.repository.OrderRepository;
import com.example.deliverytracker.order.service.OrderService;
import com.example.deliverytracker.payment.dto.PaymentApprovalRequest;
import com.example.deliverytracker.payment.dto.PaymentApprovalResult;
import com.example.deliverytracker.payment.dto.PaymentRefundResult;
import com.example.deliverytracker.payment.entity.Payment;
import com.example.deliverytracker.payment.entity.PaymentStatus;
import com.example.deliverytracker.payment.repository.PaymentRepository;
import com.example.deliverytracker.user.entity.User;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class PaymentService {

    private final PaymentRepository paymentRepository;

    private final OrderService orderService;

    private final PaymentGateway paymentGateway;

    private final OrderRepository orderRepository;

    private final PaymentTransactionService paymentTransactionService;

    private final PlatformTransactionManager transactionManager;

    private final ObjectMapper objectMapper;

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Payment createCheckout(OrderCreateRequest request, User user, Long userCouponId, String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 100) {
            throw new IllegalArgumentException("올바르지 않은 멱등성 키입니다.");
        }

        String requestHash = createRequestHash(request, user, userCouponId);

        Optional<Payment> existingPayment = paymentRepository.findByIdempotencyKey(idempotencyKey);

        if (existingPayment.isPresent()) {
            return validateIdempotency(existingPayment.get(), user, requestHash);
        }

        TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);

        try {
            return Objects.requireNonNull(transactionTemplate.execute(status -> {

                Optional<Payment> duplicatedPayment = paymentRepository.findByIdempotencyKey(idempotencyKey);

                if (duplicatedPayment.isPresent()) {
                    return validateIdempotency(duplicatedPayment.get(), user, requestHash);
                }

                Order order = orderService.createPendingOrder(request, user, userCouponId);

                Payment payment = Payment.create(order, order.getTotalPrice(), request.getPaymentMethod(), idempotencyKey, requestHash);

                return paymentRepository.save(payment);
            }));

        } catch (DataIntegrityViolationException e) {

            Payment duplicatedPayment = paymentRepository.findByIdempotencyKey(idempotencyKey).orElseThrow(() -> e);

            return validateIdempotency(duplicatedPayment, user, requestHash);
        }
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Payment approvePayment(Long paymentId, PaymentApprovalRequest request, User user) {

        Payment payment = paymentTransactionService.startApproval(paymentId, request, user);

        PaymentApprovalResult result;

        try {
            result = paymentGateway.approve(payment, request.paymentKey());

        } catch (RestClientException e) {

            paymentTransactionService.markApprovalUnknown(paymentId, e.getMessage(), user);

            throw new IllegalStateException("결제 승인 결과를 확인할 수 없습니다. 잠시 후 결제 상태를 확인해 주세요.", e);
        }

        if (result == null) {

            paymentTransactionService.markApprovalUnknown(paymentId, "PG 승인 결과가 존재하지 않습니다.", user);

            throw new IllegalStateException("PG 승인 결과를 확인할 수 없습니다.");
        }

        if (!result.success()) {
            return paymentTransactionService.failApproval(paymentId, result.failureReason(), user);
        }

        return paymentTransactionService.completeApproval(paymentId, result, user);
    }

    // 결제 승인 전 취소 처리
    @Transactional
    public Payment cancelPayment(Long paymentId, User user) {

        return paymentTransactionService.cancelPayment(paymentId, user);
    }

    //기존 주문의 결제 재시도
    @Transactional
    public Payment retryPayment(Long orderId, User user, String idempotencyKey) {

        if (user.getRole() != User.Role.USER) {
            throw new EntityNotFoundException("일반 사용자만 재결제할 수 있습니다.");
        }

        validateIdempotencyKey(idempotencyKey);

        String requestHash = createRetryRequestHash(orderId, user);

        Optional<Payment> existingPayment = paymentRepository.findByIdempotencyKey(idempotencyKey);

        if (existingPayment.isPresent()) {
            return validateIdempotency(existingPayment.get(), user, requestHash);
        }

        TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);

        try {
            return Objects.requireNonNull(
                    transactionTemplate.execute(status -> {

                        Order order = orderRepository.findByIdForUpdate(orderId)
                                .orElseThrow(() -> new EntityNotFoundException("주문 정보를 찾을 수 없습니다."));

                        Optional<Payment> duplicatedPayment = paymentRepository.findByIdempotencyKey(idempotencyKey);

                        if (duplicatedPayment.isPresent()) {
                            return validateIdempotency(duplicatedPayment.get(), user, requestHash);
                        }

                        if (!Objects.equals(order.getUser().getId(), user.getId())) {
                            throw new IllegalArgumentException("주문한 사용자만 결제 가능합니다.");
                        }

                        if (order.getStatus() != Order.Status.PENDING) {
                            throw new IllegalStateException("결제 대기 상태의 주문만 재결제할 수 있습니다.");
                        }

                        boolean hasActivePayment =
                                paymentRepository.existsByOrder_IdAndStatusIn(
                                        orderId,
                                        List.of(
                                                PaymentStatus.READY,
                                                PaymentStatus.APPROVING,
                                                PaymentStatus.APPROVAL_UNKNOWN,
                                                PaymentStatus.APPROVED,
                                                PaymentStatus.REFUNDING,
                                                PaymentStatus.REFUND_UNKNOWN,
                                                PaymentStatus.REFUNDED
                                        )
                                );

                        if (hasActivePayment) {
                            throw new IllegalStateException("진행 중이거나 이미 처리된 결제가 있습니다.");
                        }

                        Payment previousPayment = paymentRepository.findFirstByOrder_IdOrderByCreatedAtDescIdDesc(orderId)
                                        .orElseThrow(() -> new IllegalStateException("재결제할 기존 결제 내역이 없습니다."));

                        if (previousPayment.getStatus() != PaymentStatus.FAILED && previousPayment.getStatus() != PaymentStatus.CANCELED) {
                            throw new IllegalStateException("실패하거나 취소된 결제만 재시도할 수 있습니다.");
                        }

                        if (order.getUserCoupon() != null) {
                            UserCoupon userCoupon = order.getUserCoupon();

                            if (userCoupon.isUsed() || !Objects.equals(userCoupon.getReservedOrderId(),order.getId())) {
                                throw new IllegalStateException("주문에 적용된 쿠폰 예약을 확인할 수 없습니다.");
                            }
                        }

                        Payment newPayment = Payment.create(order, order.getTotalPrice(), previousPayment.getMethod(), idempotencyKey, requestHash);

                        return paymentRepository.save(newPayment);
                    })
            );

        } catch (DataIntegrityViolationException e) {

            Payment duplicatedPayment = paymentRepository.findByIdempotencyKey(idempotencyKey).orElseThrow(() -> e);

            return validateIdempotency(duplicatedPayment, user, requestHash);
        }
    }

    // 승인된 결제 환불 처리
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Payment refundPayment(Long paymentId, String refundReason, User user) {

        if (refundReason == null || refundReason.isBlank()) {
            throw new IllegalArgumentException("환불 사유를 입력해야 합니다.");
        }

        Payment payment = paymentTransactionService.startRefund(paymentId, user);

        PaymentRefundResult result;

        try{
            result = paymentGateway.refund(payment,refundReason);
        }catch (RestClientException e){
            paymentTransactionService.markRefundUnknown(paymentId, e.getMessage(), user);

            throw new IllegalStateException("환불 결과를 확인할 수 없습니다. 잠시 후 환불 상태를 확인해 주세요.", e);
        }

        if (result == null) {

            paymentTransactionService.markRefundUnknown(paymentId, "PG 환불 결과가 존재하지 않습니다.", user);

            throw new IllegalStateException("PG 환불 결과를 확인할 수 없습니다.");
        }

        if (!result.success()) {
            paymentTransactionService.failRefund(paymentId, result.failureReason(), user);

            throw new IllegalStateException("환불에 실패했습니다: " + result.failureReason());
        }

        return paymentTransactionService.completeRefund(paymentId, result, user);
    }

    //주문 취소에 따른 결제 시도 취소
    @Transactional(propagation = Propagation.MANDATORY)
    public Payment cancelPaymentForOrder(Long paymentId, Long orderId) {

        Payment payment = paymentRepository.findByIdAndOrderIdForUpdate(paymentId, orderId)
                .orElseThrow(() -> new EntityNotFoundException("주문에 연결된 결제 정보를 찾을 수 없습니다.")
                );

        if (payment.getStatus() != PaymentStatus.READY) {
            throw new IllegalStateException("결제 대기 상태에서만 취소할 수 있습니다.");
        }

        payment.cancel();

        return payment;
    }

     //주문 취소에 따른 결제 환불
    @Transactional(propagation = Propagation.MANDATORY)
    public PaymentRefundResult refundPaymentForOrder(Long paymentId, Long orderId, String refundReason) {

        if (refundReason == null || refundReason.isBlank()) {
            throw new IllegalArgumentException("환불 사유를 입력해야 합니다.");
        }

        Payment payment = paymentTransactionService.startRefundForOrder(paymentId, orderId);

        PaymentRefundResult result;

        try {
            result = paymentGateway.refund(payment, refundReason);

        } catch (RestClientException e) {

            paymentTransactionService.markRefundUnknownForOrder(paymentId, orderId, e.getMessage());

            throw new IllegalStateException("환불 결과를 확인할 수 없습니다. 잠시 후 환불 상태를 확인해 주세요.", e);
        }

        if (result == null) {

            paymentTransactionService.markRefundUnknownForOrder(paymentId, orderId, "PG 환불 결과가 존재하지 않습니다.");

            throw new IllegalStateException("PG 환불 결과를 확인할 수 없습니다.");
        }

        if (!result.success()) {

            paymentTransactionService.failRefundForOrder(paymentId, orderId, result.failureReason());

            throw new IllegalStateException("환불에 실패했습니다: " + result.failureReason());
        }

        return result;
    }

    private Payment validateIdempotency(Payment payment, User user, String requestHash) {

        if (!Objects.equals(payment.getOrder().getUser().getId(), user.getId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 사용된 멱등성 키입니다.");
        }

        if (!Objects.equals(payment.getRequestHash(), requestHash)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "동일한 멱등성 키로 다른 요청을 전송할 수 없습니다.");
        }

        return payment;
    }

    private void validateIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 100) {
            throw new IllegalArgumentException("올바르지 않은 멱등성 키입니다.");
        }
    }

    private String createRequestHash(OrderCreateRequest request, User user, Long userCouponId) {
        List<CheckoutItemFingerprint> items =
                Optional.ofNullable(request.getItems())
                        .orElse(Collections.emptyList())
                        .stream()
                        .map(item -> {
                            List<Long> optionIds =
                                    Optional.ofNullable(item.getOptionIds())
                                            .orElse(Collections.emptyList())
                                            .stream()
                                            .sorted(Comparator.nullsFirst(Long::compareTo))
                                            .toList();

                            return new CheckoutItemFingerprint(item.getProductId(), item.getQuantity(), optionIds);
                        })
                        .sorted(Comparator.comparing(
                                        (CheckoutItemFingerprint item) ->
                                                String.valueOf(item.productId())
                                ).thenComparing(
                                        item -> String.valueOf(item.quantity())
                                ).thenComparing(
                                        item -> item.optionIds().toString()
                                )
                        )
                        .toList();

        CheckoutFingerprint fingerprint = new CheckoutFingerprint(user.getId(), request.getStoreId(), request.getDeliveryAddressId(), userCouponId, request.getPaymentMethod(), items);

        try {
            byte[] requestBytes = objectMapper.writeValueAsBytes(fingerprint);

            byte[] hashBytes = MessageDigest.getInstance("SHA-256")
                    .digest(requestBytes);

            return HexFormat.of().formatHex(hashBytes);

        } catch (JsonProcessingException | NoSuchAlgorithmException e) {
            throw new IllegalStateException("요청 해시 생성에 실패했습니다.", e
            );
        }
    }

    private String createRetryRequestHash(Long orderId, User user) {
        RetryFingerprint fingerprint = new RetryFingerprint(user.getId(), orderId);

        try {
            byte[] requestBytes = objectMapper.writeValueAsBytes(fingerprint);

            byte[] hashBytes = MessageDigest.getInstance("SHA-256").digest(requestBytes);

            return HexFormat.of().formatHex(hashBytes);

        } catch (JsonProcessingException | NoSuchAlgorithmException e) {
            throw new IllegalStateException("재결제 요청 해시 생성에 실패했습니다.", e);
        }
    }

    private record CheckoutFingerprint(Long userId, Long storeId, Long deliveryAddressId, Long userCouponId, String paymentMethod, List<CheckoutItemFingerprint> items) {
    }

    private record CheckoutItemFingerprint(Long productId, Integer quantity, List<Long> optionIds) {
    }

    private record RetryFingerprint(Long userId, Long orderId) {
    }
}