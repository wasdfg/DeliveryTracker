package com.example.deliverytracker.payment.repository;


import com.example.deliverytracker.payment.entity.Payment;
import com.example.deliverytracker.payment.entity.PaymentStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface PaymentRepository extends JpaRepository<Payment, Long> {

    Optional<Payment> findByIdAndOrder_User_Id(Long paymentId, Long userId);

    List<Payment> findAllByOrder_IdOrderByCreatedAtDesc(Long orderId);

    Optional<Payment> findFirstByOrder_IdAndStatusOrderByCreatedAtDesc(Long orderId, PaymentStatus status);

    boolean existsByOrder_IdAndStatus(Long orderId, PaymentStatus status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
        SELECT p
        FROM Payment p
        WHERE p.id = :paymentId
          AND p.order.user.id = :userId
        """)
    Optional<Payment> findByIdAndUserIdForUpdate(@Param("paymentId") Long paymentId, @Param("userId") Long userId);

    Optional<Payment> findFirstByOrder_IdOrderByCreatedAtDescIdDesc(Long orderId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
    SELECT p
    FROM Payment p
    WHERE p.id = :paymentId
      AND p.order.id = :orderId
    """)
    Optional<Payment> findByIdAndOrderIdForUpdate(@Param("paymentId") Long paymentId, @Param("orderId") Long orderId);

    boolean existsByOrder_IdAndStatusIn(Long orderId, Collection<PaymentStatus> statuses);

    Page<Payment> findByStatusInAndUpdatedAtBeforeOrderByUpdatedAtAscIdAsc(Collection<PaymentStatus> statuses, LocalDateTime cutoff, Pageable pageable);

    @Query("""
        SELECT p.order.id
        FROM Payment p
        WHERE p.id = :paymentId
        """)
    Optional<Long> findOrderIdByPaymentId(@Param("paymentId") Long paymentId);

    @Query("""
    SELECT p
    FROM Payment p
    JOIN FETCH p.order o
    JOIN FETCH o.user u
    WHERE p.idempotencyKey = :idempotencyKey
    """)
    @Transactional(readOnly = true)
    Optional<Payment> findByIdempotencyKey(
            @Param("idempotencyKey") String idempotencyKey
    );
}
