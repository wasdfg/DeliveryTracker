package com.example.deliverytracker.store.repository;

import com.example.deliverytracker.store.entity.Product;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ProductRepository extends JpaRepository<Product, Long> {
    Optional<Product> findByIdAndStoreId(Long productId, Long id);

    @EntityGraph(attributePaths = {"optionGroups", "optionGroups.options"})
    List<Product> findByStoreId(Long storeId);

    Page<Product> findListByStoreId(Long storeId, Pageable pageable);

    @EntityGraph(attributePaths = {"optionGroups", "optionGroups.options"})
    @Query("""
        SELECT DISTINCT p
        FROM Product p
        WHERE p.store.id = :storeId
        AND p.isDelete = false
    """)
    List<Product> findVisibleProductsByStoreId(@Param("storeId") Long storeId);

    @Query(
            value = """
            SELECT p
            FROM Product p
            WHERE p.store.id = :storeId
            AND p.isDelete = false
        """,
            countQuery = """
            SELECT COUNT(p)
            FROM Product p
            WHERE p.store.id = :storeId
            AND p.isDelete = false
        """
    )
    Page<Product> findVisiblePageByStoreId(@Param("storeId") Long storeId, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
    SELECT p
    FROM Product p
    WHERE p.id IN :productIds
    AND p.store.id = :storeId
    AND p.isDelete = false
    ORDER BY p.id ASC
    """)
    List<Product> findProductsForUpdate(@Param("productIds") Collection<Long> productIds, @Param("storeId") Long storeId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
    SELECT p
    FROM Product p
    WHERE p.id IN :productIds
    ORDER BY p.id ASC
    """)
    List<Product> findAllByIdInForStockRestore(
            @Param("productIds") Collection<Long> productIds
    );
}
