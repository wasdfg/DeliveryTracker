package com.example.deliverytracker.order.entity;

import com.example.deliverytracker.common.BaseEntity;
import com.example.deliverytracker.coupon.entity.UserCoupon;
import com.example.deliverytracker.delivery.entity.Delivery;
import com.example.deliverytracker.review.entity.Review;
import com.example.deliverytracker.store.entity.Store;
import com.example.deliverytracker.user.entity.User;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.BatchSize;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "orders")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
@Builder
public class Order extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // 주문자
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @OneToOne(fetch = FetchType.LAZY, cascade = CascadeType.ALL)
    @JoinColumn(name = "delivery_id")
    private Delivery delivery;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "store_id")
    @BatchSize(size = 100)
    private Store store;

    @OneToOne(mappedBy = "order")
    private Review review;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status;

    @Column(nullable = false)
    private String pickupAddress;

    @Column(nullable = false)
    private String deliveryAddress;

    private Double deliveryLatitude;  // 배달지 위도
    private Double deliveryLongitude; // 배달지 경도

    @Column(nullable = false)
    private BigDecimal totalPrice;

    private LocalDateTime requestedAt;
    private LocalDateTime canceledAt;

    private boolean deleted;

    @Column(name = "estimated_delivery_time")
    private String estimatedDeliveryTime;

    private String cancellationReason;

    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true)
    @BatchSize(size = 100)
    @Builder.Default
    private List<OrderItem> orderItems = new ArrayList<>();

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_coupon_id")
    private UserCoupon userCoupon;

    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal discountAmount = BigDecimal.ZERO;

    @Column(length = 20)
    private String cancellationActor;

    private LocalDateTime cancellationRequestedAt;

    @Column(nullable = false)
    private boolean stockReserved = false;

    public enum Status {
        PENDING,            // 신규 주문
        ACCEPTED,     // 주문 접수됨
        PREPARING,          // 음식 조리 중
        READY_FOR_PICKUP,   // 라이더 픽업 대기
        DELIVERING,           // 배달 중
        COMPLETED,          // 배달완료
        CANCELED            // 주문 취소
    }

    public void cancel(Status status) {
        this.status = status;
        if (status == Status.CANCELED) {
            this.canceledAt = LocalDateTime.now();
        }
    }

    public void registerDelivery(Delivery delivery) {
        this.delivery = delivery;
    }

    public void changeStatus(Status newStatus) {
        this.status = newStatus;
    }

    public void updateStatus(Status nextStatus) {
        if (this.status == Status.CANCELED || this.status == Status.COMPLETED) {
            throw new IllegalStateException("이미 종료된 주문은 상태를 변경할 수 없습니다.");
        }

        boolean isValid = switch (this.status) {
            case PENDING -> nextStatus == Status.ACCEPTED || nextStatus == Status.CANCELED;
            case ACCEPTED -> nextStatus == Status.PREPARING || nextStatus == Status.CANCELED;
            case PREPARING -> nextStatus == Status.READY_FOR_PICKUP;
            case READY_FOR_PICKUP -> nextStatus == Status.DELIVERING;
            case DELIVERING -> nextStatus == Status.COMPLETED;
            default -> false;
        };

        if (!isValid) {
            throw new IllegalStateException(
                    String.format("[%s] 상태에서 [%s] 상태로 변경할 수 없습니다.", this.status, nextStatus)
            );
        }

        this.status = nextStatus;
    }

    public void delete(boolean deleted){
        this.deleted = deleted;
    }

    public void cancelBySystem(String cancellationReason) {
        this.status = Order.Status.CANCELED;

        this.cancellationReason = cancellationReason;
    }

    public void completeBySystem() {
        this.status = Order.Status.COMPLETED;
    }

    public void requestCancellation(String reason, String actor) {

        if (this.status == Status.CANCELED || this.status == Status.COMPLETED) {
            throw new IllegalStateException("현재 주문 상태에서는 취소 요청을 할 수 없습니다.");
        }

        this.cancellationReason = reason;
        this.cancellationActor = actor;
        this.cancellationRequestedAt = LocalDateTime.now();
    }

    public void completeCancellation() {

        if (this.status != Status.PENDING && this.status != Status.ACCEPTED) {
            throw new IllegalStateException("현재 주문 상태에서는 취소할 수 없습니다.");
        }

        this.status = Status.CANCELED;
        this.canceledAt = LocalDateTime.now();
    }

    public void clearCancellationRequest() {

        this.cancellationReason = null;
        this.cancellationActor = null;
        this.cancellationRequestedAt = null;
    }

    // 재고 예약 완료 표시
    public void markStockReserved() {
        this.stockReserved = true;
    }

    // 재고 예약 해제 표시
    public void releaseStockReservation() {
        this.stockReserved = false;
    }
}