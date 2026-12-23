package com.example.deliverytracker.rider.repository;

import com.example.deliverytracker.rider.entity.Rider;
import io.lettuce.core.dynamic.annotation.Param;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;

import java.util.Optional;

public interface RiderRepository extends JpaRepository<Rider,Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints({
            @QueryHint(name = "jakarta.persistence.lock.timeout", value = "3000")
    })
    @Query("SELECT r FROM Rider r WHERE r.id = :riderId")
    Optional<Rider> findByIdForUpdate(@Param("riderId") Long riderId);
}
