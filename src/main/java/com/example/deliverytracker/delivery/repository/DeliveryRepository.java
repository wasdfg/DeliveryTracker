package com.example.deliverytracker.delivery.repository;

import com.example.deliverytracker.delivery.entity.Delivery;
import com.example.deliverytracker.delivery.entity.DeliveryStatus;
import io.lettuce.core.dynamic.annotation.Param;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;

import java.util.Collection;
import java.util.Optional;

public interface DeliveryRepository extends JpaRepository<Delivery,Long> {

    Page<Delivery> findByRequesterId(Long requesterId, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints({@QueryHint(name = "javax.persistence.lock.timeout", value = "3000")})
    Optional<Delivery> findById(Long deliveryId);

    Page<Delivery> findByStatusAndRiderIsNull(Pageable pageable);

    Page<Delivery> findByRiderId(Long riderId,Pageable pageable);

    Optional<Delivery> findByOrder_IdAndRider_Id(Long orderId, Long riderId);

    boolean existsByOrder_Id(Long orderId);

    boolean existsByRiderIdAndStatusIn(Long riderId, Collection<DeliveryStatus> statuses);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints({
            @QueryHint(name = "jakarta.persistence.lock.timeout", value = "3000")
    })
    @Query("SELECT d FROM Delivery d WHERE d.id = :deliveryId")
    Optional<Delivery> findByIdForUpdate(@Param("deliveryId") Long deliveryId);
}
