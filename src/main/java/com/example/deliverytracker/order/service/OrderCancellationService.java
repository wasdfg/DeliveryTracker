package com.example.deliverytracker.order.service;

import com.example.deliverytracker.coupon.service.CouponService;
import com.example.deliverytracker.order.entity.Order;
import com.example.deliverytracker.order.entity.OrderItem;
import com.example.deliverytracker.order.repository.OrderRepository;
import com.example.deliverytracker.payment.dto.PaymentRefundLookupResult;
import com.example.deliverytracker.payment.dto.PaymentRefundResult;
import com.example.deliverytracker.payment.entity.Payment;
import com.example.deliverytracker.payment.repository.PaymentRepository;
import com.example.deliverytracker.payment.service.PaymentService;
import com.example.deliverytracker.payment.service.PaymentTransactionService;
import com.example.deliverytracker.store.entity.Product;
import com.example.deliverytracker.store.repository.ProductRepository;
import com.example.deliverytracker.user.entity.User;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
@RequiredArgsConstructor
public class OrderCancellationService {

    private final OrderRepository orderRepository;

    private final PaymentRepository paymentRepository;

    private final OrderService orderService;

    private final PaymentService paymentService;

    private final PaymentTransactionService paymentTransactionService;

    private final CouponService couponService;

    private final PlatformTransactionManager transactionManager;

    private final ProductRepository productRepository;


    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Order cancelOrder(Long orderId, String cancelReason, User user) {

        CancellationPreparation preparation = executeTransaction(() -> prepareCancellation(orderId, user));

        if (!preparation.refundRequired()) {
            return preparation.completedOrder();
        }

        PaymentRefundResult result = paymentService.refundPaymentForOrder(preparation.paymentId(), orderId, cancelReason);

        return executeTransaction(() -> completeCancellation(orderId, preparation.paymentId(), result, user));
    }


    // 주문 취소 사전 처리
    private CancellationPreparation prepareCancellation(Long orderId, User user) {

        Order order = orderRepository.findByIdForUpdate(orderId).orElseThrow(() -> new EntityNotFoundException("주문 정보를 찾을 수 없습니다."));

        validateCancellationPermission(order, user);

        validateOrderStatus(order);

        Payment payment = paymentRepository.findFirstByOrder_IdOrderByCreatedAtDescIdDesc(orderId).orElse(null);

        if (payment == null) {
            Order canceledOrder = completeCancellationWithoutRefund(order, user);

            return new CancellationPreparation(null, false, canceledOrder);
        }

        return switch (payment.getStatus()) {
            case READY -> {
                paymentTransactionService.cancelPaymentForOrder(payment.getId(), orderId);

                Order canceledOrder = completeCancellationWithoutRefund(order, user);

                yield new CancellationPreparation(payment.getId(), false, canceledOrder);
            }

            case APPROVED -> new CancellationPreparation(payment.getId(), true, null);

            case FAILED, CANCELED, REFUNDED -> {
                Order canceledOrder = completeCancellationWithoutRefund(order, user);

                yield new CancellationPreparation(payment.getId(), false, canceledOrder);
            }

            case APPROVING, APPROVAL_UNKNOWN, REFUNDING, REFUND_UNKNOWN ->
                    throw new IllegalStateException("결제 또는 환불 처리 결과를 확인한 후 주문을 취소할 수 있습니다.");
        };
    }


    // 환불 성공 후 주문 취소
    private Order completeCancellation(Long orderId, Long paymentId, PaymentRefundResult result, User user) {

        Order order = orderRepository.findByIdForUpdate(orderId).orElseThrow(() -> new EntityNotFoundException("주문 정보를 찾을 수 없습니다."));

        validateCancellationPermission(order, user);

        validateOrderStatus(order);

        Payment latestPayment = paymentRepository.findFirstByOrder_IdOrderByCreatedAtDescIdDesc(orderId)
                .orElseThrow(() -> new EntityNotFoundException("결제 정보를 찾을 수 없습니다."));

        if (!Objects.equals(latestPayment.getId(), paymentId)) {
            throw new IllegalStateException("주문에 연결된 최신 결제 정보가 변경되었습니다.");
        }

        paymentTransactionService.completeRefundForOrder(paymentId, orderId, result);

        releaseCouponReservation(order);

        return orderService.cancelOrderAfterPayment(orderId, user);
    }

    // 환불이 필요 없는 주문 취소
    private Order completeCancellationWithoutRefund(Order order, User user) {

        releaseCouponReservation(order);

        return orderService.cancelOrderAfterPayment(order.getId(), user);
    }

    // 쿠폰 예약 해제
    private void releaseCouponReservation(Order order) {

        if (order.getUserCoupon() != null && !order.getUserCoupon().isUsed()) {

            couponService.releaseCouponReservation(order.getUser().getId(), order.getUserCoupon().getId(), order.getId());
        }
    }

    // 취소 권한 검증
    private void validateCancellationPermission(Order order, User user) {

        boolean isCustomer = user.getRole() == User.Role.USER && order.getUser().getId().equals(user.getId());

        boolean isStoreOwner = user.getRole() == User.Role.STORE_OWNER && order.getStore().getOwner().getId().equals(user.getId());

        if (!isCustomer && !isStoreOwner) {
            throw new AccessDeniedException("해당 주문을 취소할 권한이 없습니다.");
        }
    }

    // 주문 상태 검증
    private void validateOrderStatus(Order order) {

        if (order.getStatus() != Order.Status.PENDING && order.getStatus() != Order.Status.ACCEPTED) {
            throw new IllegalStateException("현재 주문 상태에서는 취소할 수 없습니다.");
        }
    }

    // 트랜잭션 실행
    private <T> T executeTransaction(java.util.function.Supplier<T> action) {

        TransactionTemplate template = new TransactionTemplate(transactionManager);

        return template.execute(status -> action.get());
    }

    // 취소 사전 처리 결과
    private record CancellationPreparation(Long paymentId, boolean refundRequired, Order completedOrder) {
    }

    private void restoreReservedStock(Order order) {

        if (!order.isStockReserved()) {
            return;
        }

        Map<Long, Integer> restoreQuantities = new HashMap<>();

        for (OrderItem orderItem : order.getOrderItems()) {

            Product product = orderItem.getProduct();

            if (product == null) {
                throw new IllegalStateException("주문 상품의 상품 정보를 찾을 수 없습니다.");
            }

            try {
                restoreQuantities.merge(product.getId(), orderItem.getQuantity(), Math::addExact);
            } catch (ArithmeticException e) {
                throw new IllegalStateException("재고 복구 수량이 올바르지 않습니다.", e);
            }
        }

        if (restoreQuantities.isEmpty()) {
            return;
        }

        List<Product> lockedProducts = productRepository.findAllByIdInForStockRestore(restoreQuantities.keySet());

        Map<Long, Product> productsById = new HashMap<>();

        for (Product product : lockedProducts) {
            productsById.put(product.getId(), product);
        }

        if (productsById.size() != restoreQuantities.size()) {
            throw new EntityNotFoundException("재고를 복구할 상품 정보를 찾을 수 없습니다.");
        }

        for (Map.Entry<Long, Integer> entry : restoreQuantities.entrySet()) {

            Product product = productsById.get(entry.getKey());

            product.restoreStock(entry.getValue());
        }

        order.releaseStockReservation();
    }

    // 자동 환불 복구 후 주문 취소 및 재고 복구
    @Transactional
    public void completeCancellationFromRecovery(Long paymentId, Long orderId, PaymentRefundLookupResult result) {

        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new EntityNotFoundException("주문 정보를 찾을 수 없습니다."));

        if (order.getStatus() != Order.Status.CANCELED && order.getStatus() != Order.Status.PENDING && order.getStatus() != Order.Status.ACCEPTED) {

            throw new IllegalStateException("현재 주문 상태에서는 환불 복구를 진행할 수 없습니다.");
        }

        paymentTransactionService.completeRefundFromRecovery(paymentId, orderId, result);

        if (order.getStatus() != Order.Status.CANCELED) {

            releaseCouponReservation(order);

            orderService.cancelOrderAfterPaymentFromRecovery(orderId);
        }

        restoreReservedStock(order);
    }
}
