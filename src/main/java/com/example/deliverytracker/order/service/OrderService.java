package com.example.deliverytracker.order.service;

import com.example.deliverytracker.coupon.entity.UserCoupon;
import com.example.deliverytracker.coupon.service.CouponService;
import com.example.deliverytracker.delivery.entity.DeliveryAddress;
import com.example.deliverytracker.delivery.repository.DeliveryAddressRepository;
import com.example.deliverytracker.notification.entity.NotificationType;
import com.example.deliverytracker.notification.service.NotificationService;
import com.example.deliverytracker.order.dto.OrderCreateRequest;
import com.example.deliverytracker.order.dto.OrderHistoryDto;
import com.example.deliverytracker.order.dto.OrderResponse;
import com.example.deliverytracker.order.entity.Order;
import com.example.deliverytracker.order.entity.OrderHistory;
import com.example.deliverytracker.order.entity.OrderOption;
import com.example.deliverytracker.order.repository.OrderHistoryRepository;
import com.example.deliverytracker.payment.entity.Payment;
import com.example.deliverytracker.payment.repository.PaymentRepository;
import com.example.deliverytracker.redis.dto.OrderCreatedEvent;
import com.example.deliverytracker.order.entity.OrderItem;
import com.example.deliverytracker.order.repository.OrderRepository;
import com.example.deliverytracker.redis.RedisPublisher;
import com.example.deliverytracker.store.entity.Option;
import com.example.deliverytracker.store.entity.Product;
import com.example.deliverytracker.store.entity.Store;
import com.example.deliverytracker.store.repository.OptionRepository;
import com.example.deliverytracker.store.repository.ProductRepository;
import com.example.deliverytracker.store.repository.StoreRepository;
import com.example.deliverytracker.store.service.BlacklistService;
import com.example.deliverytracker.store.service.ProductService;
import com.example.deliverytracker.user.entity.User;
import com.example.deliverytracker.util.geocoding.GeocodingService;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@RequiredArgsConstructor
@Service
public class OrderService {

    private final StoreRepository storeRepository;

    private final OrderRepository orderRepository;

    private final ProductRepository productRepository;

    private final RedisPublisher redisPublisher;

    private final CouponService couponService;

    private final ProductService productService;

    private final BlacklistService blacklistService;

    private final OptionRepository optionRepository;

    private final NotificationService notificationService;

    private final OrderHistoryRepository orderHistoryRepository;

    private final DeliveryAddressRepository deliveryAddressRepository;

    private final PaymentRepository paymentRepository;

    @Transactional
    public void createOrder(OrderCreateRequest request, User user, Long userCouponId){
        if(!user.getRole().equals(User.Role.USER)){
            throw new EntityNotFoundException("일반 사용자만 주문할 수 있습니다.");
        }

        Store store = storeRepository.findByIdAndActiveTrue(request.getStoreId())
                .orElseThrow(() -> new EntityNotFoundException("가게 정보가 없습니다."));

        blacklistService.validateNotBlacklisted(request.getStoreId(), user.getId());

        if (!store.isCurrentlyOrderable()) {
            throw new IllegalStateException("현재 주문 가능한 시간이 아닙니다.");
        }

        List<OrderItem> orderItems = new ArrayList<>();

        BigDecimal totalPrice = BigDecimal.valueOf(0);

        BigDecimal discountAmount = BigDecimal.valueOf(0);

        Map<Long, Integer> requestedQuantities = new HashMap<>();

        for (OrderCreateRequest.Item item : request.getItems()) {

            if (item.getQuantity() == null || item.getQuantity() <= 0) {
                throw new IllegalArgumentException("상품 수량은 1개 이상이어야 합니다.");
            }

            requestedQuantities.merge(item.getProductId(), item.getQuantity(), Integer::sum);

            Product product = productRepository.findByIdAndStoreId(item.getProductId(), store.getId())
                    .orElseThrow(() -> new EntityNotFoundException("상품 정보를 찾을 수 없습니다."));

            productService.validateProductAvailability(product, requestedQuantities.get(product.getId()));

            BigDecimal itemTotal = product.getPrice().multiply(BigDecimal.valueOf(item.getQuantity()));

            totalPrice = totalPrice.add(itemTotal);

            OrderItem orderItem = OrderItem.builder()
                    .product(product)
                    .name(product.getName())
                    .price(product.getPrice())
                    .quantity(item.getQuantity())
                    .imageUrl(product.getImageUrl())
                    .build();

            BigDecimal itemOptionsTotalPrice = BigDecimal.ZERO;

            if (item.getOptionIds() != null && !item.getOptionIds().isEmpty()) {
                List<Option> selectedOptions = optionRepository.findAllByIdIn(item.getOptionIds());

                for (Option opt : selectedOptions) {
                    OrderOption orderOption = OrderOption.builder()
                            .name(opt.getName())
                            .price(opt.getAdditionalPrice())
                            .orderItem(orderItem)
                            .build();


                    orderItem.getOrderOptions().add(orderOption);

                    itemOptionsTotalPrice = itemOptionsTotalPrice.add(opt.getAdditionalPrice());
                }
            }

            BigDecimal itemFinalPrice = product.getPrice().add(itemOptionsTotalPrice)
                    .multiply(BigDecimal.valueOf(item.getQuantity()));

            orderItems.add(orderItem);
        }
        
        //주문이 생성되고 쿠폰은 결제가 될때 적용되어야함
        
        
        if (userCouponId != null) {
            discountAmount = couponService.useCoupon(user.getId(), userCouponId);
        }

        BigDecimal finalPrice = totalPrice.subtract(discountAmount);

        DeliveryAddress selectedAddress = deliveryAddressRepository.findByIdAndUserId(request.getDeliveryAddressId(), user.getId())
                .orElseThrow(() -> new EntityNotFoundException("배송지 정보를 찾을 수 없습니다."));

        if (selectedAddress.getLatitude() == null || selectedAddress.getLongitude() == null) {
            throw new IllegalStateException("배송지 좌표가 없습니다. 배송지를 수정 후 다시 시도해주세요.");
        }

        String fullAddress = selectedAddress.getAddress();

        if (selectedAddress.getDetailAddress() != null && !selectedAddress.getDetailAddress().isBlank()) {
            fullAddress += " " + selectedAddress.getDetailAddress();
        }

        if (store.getCurrentDeliveryTime() == null) {
            throw new IllegalStateException("가게에서 배달 시간을 설정하지 않아 주문할 수 없습니다.");
        }

        Order order = Order.builder()
                .user(user)
                .store(store)
                .deliveryAddress(fullAddress)
                .pickupAddress(request.getPickupAddress())
                .deliveryLatitude(selectedAddress.getLatitude()) // 변환된 위도 저장
                .deliveryLongitude(selectedAddress.getLongitude()) // 변환된 경도 저장
                .requestedAt(LocalDateTime.now())
                .estimatedDeliveryTime(store.getCurrentDeliveryTime().getDescription())
                .status(Order.Status.PENDING)
                .totalPrice(finalPrice)
                .orderItems(orderItems)
                .build();

        //결제되면 실행

        Order.Status before = order.getStatus();

        order.changeStatus(Order.Status.ACCEPTED);

        Order.Status after = order.getStatus();

        OrderHistory history = OrderHistory.create(order,before, after,"OWNER",null);

        for (OrderItem item : orderItems) {
            item.assignOrder(order);
        }

        orderRepository.save(order);

        orderHistoryRepository.save(history);

        redisPublisher.publish("order-channel", new OrderCreatedEvent(order.getId(), store.getId()));

        //notificationService.sendNewOrderNotification(order.getStore().getId(), user.getId(),order.getId());

        notificationService.createNotification(store.getOwner().getId(), NotificationType.NEW_ORDER,"새 주문이 접수되었습니다. 주문번호: " + order.getId(),"/orders/" + order.getId(),order.getId(),order.getUser().getId());

    }

    public OrderResponse findOrderInfo(Long id, User user){

        Order order = orderRepository.findOrderWithDetailsById(id)
                .orElseThrow(() -> new EntityNotFoundException("주문을 찾을 수 없습니다."));

        if (!order.getUser().getId().equals(user.getId())) {

            throw new EntityNotFoundException("주문을 조회할 권한이 없습니다.");
        }

        return OrderResponse.from(order);

    }

    public Page<OrderHistoryDto> findMyOrderHistory(String statusStr, Pageable pageable, User user){

        Page<Order> orderPage;

        if (statusStr != null && !statusStr.isBlank()) {
            try {
                Order.Status status = Order.Status.valueOf(statusStr.toUpperCase());

                orderPage = orderRepository.findAllByUserAndStatusOrderByRequestedAtDesc(user, status, pageable);

            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("유효하지 않은 주문 상태입니다: " + statusStr);
            }

        } else {
            orderPage = orderRepository.findAllByUserOrderByRequestedAtDesc(user, pageable);
        }

        return orderPage.map(order -> {
            Payment latestPayment = paymentRepository
                    .findFirstByOrder_IdOrderByCreatedAtDescIdDesc(order.getId())
                    .orElse(null);

            return new OrderHistoryDto(order, latestPayment);
        });

    }

    @Transactional
    public void updateOrderStatus(Long orderId, String statusStr, User user){

        if (user.getRole() != User.Role.STORE_OWNER) {
            throw new AccessDeniedException("가게 주인만 주문 상태를 변경할 수 있습니다.");
        }

        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new EntityNotFoundException("주문을 찾을 수 없습니다."));

        if (!order.getStore().getOwner().getId().equals(user.getId())) {
            throw new AccessDeniedException("본인 가게의 주문만 상태를 변경할 수 있습니다.");
        }

        if (statusStr == null || statusStr.isBlank()) {
            throw new IllegalArgumentException("변경할 주문 상태가 필요합니다.");
        }

        Order.Status newStatus;

        try {
            newStatus = Order.Status.valueOf(statusStr.toUpperCase());
        }catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("유효하지 않은 주문 상태입니다: " + statusStr);
        }

        Order.Status currentStatus = order.getStatus();

        // 가게에서 변경할 수 있는 주문 상태 전이 검증
        boolean canChange = switch (currentStatus) {
            case ACCEPTED -> newStatus == Order.Status.PREPARING;
            case PREPARING -> newStatus == Order.Status.READY_FOR_PICKUP;
            default -> false;
        };

        if (!canChange) {
            throw new IllegalStateException("현재 주문 상태에서는 해당 상태로 변경할 수 없습니다. " + currentStatus + " -> " + newStatus);
        }

        order.changeStatus(newStatus);

        // 주문 상태 변경 이력 저장
        OrderHistory history = OrderHistory.create(order, currentStatus, newStatus, "OWNER", null);

        orderHistoryRepository.save(history);

        // 주문자에게 상태 변경 알림
        notificationService.notifyOrderStatusChanged(order.getId(), order.getUser().getId(), newStatus);
    }

    @Transactional
    public void cancelOrder(Long orderId, User user,String reason){

        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new EntityNotFoundException("주문을 찾을 수 없습니다."));

        if (!order.getUser().getId().equals(user.getId())) {
            throw new AccessDeniedException("주문 상태를 변경할 권한이 없습니다.");
        }

        Order.Status currentStatus = order.getStatus();
        if (currentStatus == Order.Status.COMPLETED || currentStatus == Order.Status.CANCELED) {
            throw new IllegalStateException("이미 완료되었거나 취소된 주문은 취소할 수 없습니다.");
        }

        Order.Status before = order.getStatus();

        order.cancel(Order.Status.CANCELED);

        Order.Status after = order.getStatus();

        OrderHistory history = OrderHistory.create(order,before, after,"OWNER",reason);

        orderHistoryRepository.save(history);
    }

    @Transactional
    public void deleteOrder(Long orderId, User user){

        if (user.getRole() != User.Role.ADMIN) {
            throw new AccessDeniedException("주문을 삭제할 권한이 없습니다.");
        }

        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new EntityNotFoundException("주문을 찾을 수 없습니다."));

        order.delete(true);

    }

    public Page<OrderHistoryDto> findStoreOrders(Long storeId, Pageable pageable, User user) {
        Store store = storeRepository.findById(storeId).orElseThrow(() -> new EntityNotFoundException("가게를 찾을 수 없습니다."));

        if (!store.getOwner().getId().equals(user.getId())) {
            throw new AccessDeniedException("본인 가게의 주문만 조회할 수 있습니다.");
        }

        Page<Order> storeOrders = orderRepository.findAllByStoreIdOrderByRequestedAtDesc(storeId, pageable);

        return storeOrders.map(order -> {
            Payment latestPayment = paymentRepository.findFirstByOrder_IdOrderByCreatedAtDescIdDesc(order.getId()).orElse(null);

            return new OrderHistoryDto(order, latestPayment);
        });
    }

    public void autoCancelUnacceptedOrders() {

        LocalDateTime thresholdTime = LocalDateTime.now().minusMinutes(10);

        List<Order> unacceptedOrders = orderRepository.findByStatusAndCreatedAtBefore(
                Order.Status.PENDING, thresholdTime
        );

        if (unacceptedOrders.isEmpty()) return;

        for (Order order : unacceptedOrders) {
            order.cancelBySystem("시스템 자동 취소: 가게 미접수 (10분 경과)");
        }

        log.info("가게 미접수 자동 취소 처리 완료: {}건", unacceptedOrders.size());
    }

    @Transactional
    public void autoCompleteDeliveringOrders() {
        LocalDateTime thresholdTime = LocalDateTime.now().minusHours(2);

        List<Order> deliveringOrders = orderRepository.findByStatusAndCreatedAtBefore(
                Order.Status.DELIVERING, thresholdTime
        );

        if (deliveringOrders.isEmpty()) return;

        for (Order order : deliveringOrders) {
            order.completeBySystem();
        }

        log.info("배달 중 장기 체류 주문 자동 완료 처리: {}건", deliveringOrders.size());
    }

    @Transactional
    public Order createPendingOrder(OrderCreateRequest request, User user, Long userCouponId) {

        if (user.getRole() != User.Role.USER) {
            throw new EntityNotFoundException("일반 사용자만 주문할 수 있습니다.");
        }

        Store store = storeRepository.findByIdAndActiveTrue(request.getStoreId())
                .orElseThrow(() -> new EntityNotFoundException("가게 정보가 없습니다."));

        blacklistService.validateNotBlacklisted(request.getStoreId(), user.getId());

        if (!store.isCurrentlyOrderable()) {
            throw new IllegalStateException("현재 주문 가능한 시간이 아닙니다.");
        }

        if (request.getItems() == null || request.getItems().isEmpty()) {
            throw new IllegalArgumentException("주문 상품이 존재하지 않습니다.");
        }

        Map<Long, Integer> requestedQuantities = new HashMap<>();

        for (OrderCreateRequest.Item item : request.getItems()) {

            requestedQuantities.merge(item.getProductId(), item.getQuantity(), Integer::sum);

            if (item.getQuantity() == null || item.getQuantity() <= 0) {
                throw new IllegalArgumentException("상품 수량은 1개 이상이어야 합니다.");
            }

            try {
                requestedQuantities.merge(item.getProductId(), item.getQuantity(), Math::addExact);
            } catch (ArithmeticException e) {
                throw new IllegalArgumentException("상품 주문 수량이 너무 많습니다.", e);
            }
        }

        List<Product> lockedProducts = productRepository.findProductsForUpdate(requestedQuantities.keySet(), store.getId());

        Map<Long, Product> productsById = new HashMap<>();

        for (Product product : lockedProducts) {
            productsById.put(product.getId(), product);
        }

        if (productsById.size() != requestedQuantities.size()) {
            throw new EntityNotFoundException("일부 상품 정보를 찾을 수 없거나 해당 가게의 상품이 아닙니다.");
        }

        for (Map.Entry<Long, Integer> entry : requestedQuantities.entrySet()) {

            Product product = productsById.get(entry.getKey());

            Integer quantity = entry.getValue();

            productService.validateProductAvailability(product, quantity);
        }

        for (Map.Entry<Long, Integer> entry : requestedQuantities.entrySet()) {

            Product product = productsById.get(entry.getKey());

            Integer quantity = entry.getValue();

            product.reserveStock(quantity);
        }

        List<OrderItem> orderItems = new ArrayList<>();

        BigDecimal totalPrice = BigDecimal.ZERO;

        BigDecimal discountAmount = BigDecimal.ZERO;

        for (OrderCreateRequest.Item item : request.getItems()) {

            Product product = productsById.get(item.getProductId());

            OrderItem orderItem = OrderItem.builder()
                    .product(product)
                    .name(product.getName())
                    .price(product.getPrice())
                    .quantity(item.getQuantity())
                    .imageUrl(product.getImageUrl())
                    .build();

            BigDecimal itemOptionsTotalPrice = BigDecimal.ZERO;

            if (item.getOptionIds() != null && !item.getOptionIds().isEmpty()) {

                List<Option> selectedOptions = optionRepository.findAllByIdIn(item.getOptionIds());

                Set<Long> requestedOptionIds = new HashSet<>(item.getOptionIds());

                Set<Long> foundOptionIds = selectedOptions.stream()
                        .map(Option::getId)
                        .collect(Collectors.toSet());

                if (!foundOptionIds.equals(requestedOptionIds)) {
                    throw new EntityNotFoundException("일부 옵션 정보를 찾을 수 없습니다.");
                }

                for (Option opt : selectedOptions) {

                    if (opt.getOptionGroup().getProduct() == null || !opt.getOptionGroup().getProduct().getId().equals(product.getId())) {
                        throw new IllegalArgumentException("해당 상품에 속하지 않는 옵션입니다.");
                    }

                    OrderOption orderOption = OrderOption.builder()
                            .name(opt.getName())
                            .price(opt.getAdditionalPrice())
                            .orderItem(orderItem)
                            .build();

                    orderItem.getOrderOptions().add(orderOption);

                    itemOptionsTotalPrice = itemOptionsTotalPrice.add(opt.getAdditionalPrice());
                }
            }

            BigDecimal itemFinalPrice = product.getPrice()
                    .add(itemOptionsTotalPrice)
                    .multiply(BigDecimal.valueOf(item.getQuantity()));

            totalPrice = totalPrice.add(itemFinalPrice);

            orderItems.add(orderItem);
        }

        UserCoupon selectedCoupon = null;

        if (userCouponId != null) {
            selectedCoupon = couponService.findAvailableCouponForUpdate(user.getId(), userCouponId);

            discountAmount = BigDecimal.valueOf(selectedCoupon.getCoupon().getDiscountAmount());
        }

        if (discountAmount.signum() < 0) {
            throw new IllegalStateException("할인 금액이 올바르지 않습니다.");
        }

        BigDecimal finalPrice = totalPrice.subtract(discountAmount);

        if (finalPrice.signum() < 0) {
            throw new IllegalStateException("할인 금액이 주문 금액을 초과했습니다.");
        }

        DeliveryAddress deliveryAddress = deliveryAddressRepository.findByIdAndUserId(request.getDeliveryAddressId(), user.getId())
                .orElseThrow(() -> new EntityNotFoundException("배송지 정보를 찾을 수 없습니다."));

        if (deliveryAddress.getLatitude() == null || deliveryAddress.getLongitude() == null) {
            throw new IllegalStateException("배송지 좌표 정보가 없습니다.");
        }

        String fullAddress = deliveryAddress.getAddress();

        if (deliveryAddress.getDetailAddress() != null && !deliveryAddress.getDetailAddress().isBlank()) {
            fullAddress += " " + deliveryAddress.getDetailAddress();
        }

        Order order = Order.builder()
                .user(user)
                .store(store)
                .pickupAddress(store.getAddress())
                .deliveryAddress(fullAddress)
                .deliveryLatitude(deliveryAddress.getLatitude())
                .deliveryLongitude(deliveryAddress.getLongitude())
                .userCoupon(selectedCoupon)
                .discountAmount(discountAmount)
                .totalPrice(finalPrice)
                .status(Order.Status.PENDING)
                .build();

        order.markStockReserved();

        for (OrderItem orderItem : orderItems) {
            orderItem.assignOrder(order);
            order.getOrderItems().add(orderItem);
        }

        Order savedOrder = orderRepository.save(order);

        if (selectedCoupon != null) {
            selectedCoupon.reserve(savedOrder.getId());
        }

        return savedOrder;
    }

    @Transactional
    public Order acceptPaidOrder(Long orderId, User user){

        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new EntityNotFoundException("주문을 찾을 수 없습니다."));

        if (!order.getUser().getId().equals(user.getId())) {
            throw new IllegalArgumentException("본인의 주문만 접수 처리할 수 있습니다.");
        }

        if (order.getStatus() != Order.Status.PENDING) {
            throw new IllegalStateException("결제 대기 상태의 주문만 접수할 수 있습니다.");
        }

        Order.Status before = order.getStatus();

        order.changeStatus(Order.Status.ACCEPTED);

        Order.Status after = order.getStatus();

        OrderHistory history = OrderHistory.create(order,before, after,"SYSTEM","결제로 인한 상태값 변경");

        orderHistoryRepository.save(history);

        return order;
    }

    @Transactional
    public Order cancelOrderAfterPayment(Long orderId, User user) {

        Order order = orderRepository.findById(orderId).orElseThrow(() -> new EntityNotFoundException("주문을 찾을 수 없습니다."));

        boolean isCustomer = user.getRole() == User.Role.USER && order.getUser().getId().equals(user.getId());

        boolean isStoreOwner = user.getRole() == User.Role.STORE_OWNER && order.getStore().getOwner().getId().equals(user.getId());

        if (!isCustomer && !isStoreOwner) {
            throw new AccessDeniedException("주문 취소 권한이 없습니다.");
        }

        validateCancellationStatus(order);

        String actor = order.getCancellationActor() != null ? order.getCancellationActor() : isCustomer ? "USER" : "OWNER";

        String reason = order.getCancellationReason();

        Order.Status before = order.getStatus();

        order.completeCancellation();

        OrderHistory history = OrderHistory.create(order, before, order.getStatus(), actor, reason);

        orderHistoryRepository.save(history);

        return order;
    }

    // PG 승인 결과 복구에 따른 주문 접수
    @Transactional(propagation = Propagation.MANDATORY)
    public Order acceptPaidOrderFromRecovery(Long orderId) {

        Order order = orderRepository.findById(orderId).orElseThrow(() -> new EntityNotFoundException("주문을 찾을 수 없습니다."));

        if (order.getStatus() == Order.Status.ACCEPTED) {
            return order;
        }

        if (order.getStatus() != Order.Status.PENDING) {
            throw new IllegalStateException("결제 대기 상태의 주문만 접수할 수 있습니다.");
        }

        Order.Status before = order.getStatus();

        order.changeStatus(Order.Status.ACCEPTED);

        OrderHistory history = OrderHistory.create(order, before, order.getStatus(), "SYSTEM", "결제 승인 복구로 인한 주문 접수");

        orderHistoryRepository.save(history);

        return order;
    }

    // PG 환불 복구에 따른 주문 취소
    @Transactional(propagation = Propagation.MANDATORY)
    public Order cancelOrderAfterPaymentFromRecovery(Long orderId) {

        Order order = orderRepository.findById(orderId).orElseThrow(() -> new EntityNotFoundException("주문을 찾을 수 없습니다."));

        if (order.getCancellationRequestedAt() == null) {throw new IllegalStateException("주문 취소 요청 정보를 확인할 수 없습니다.");
        }

        validateCancellationStatus(order);

        String actor = order.getCancellationActor() != null ? order.getCancellationActor() : "SYSTEM";

        String reason = order.getCancellationReason();

        Order.Status before = order.getStatus();

        order.completeCancellation();

        OrderHistory history = OrderHistory.create(order, before, order.getStatus(), actor, reason);

        orderHistoryRepository.save(history);

        return order;
    }

    private void validateCancellationStatus(Order order) {

        if (order.getStatus() != Order.Status.PENDING && order.getStatus() != Order.Status.ACCEPTED) {
            throw new IllegalStateException("현재 주문 상태에서는 취소할 수 없습니다.");
        }
    }
}
