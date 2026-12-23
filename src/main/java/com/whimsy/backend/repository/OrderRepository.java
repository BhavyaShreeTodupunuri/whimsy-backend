
package com.whimsy.backend.repository;

import com.whimsy.backend.entity.OrderRecord;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface OrderRepository
        extends JpaRepository<OrderRecord, Long> {

    List<OrderRecord> findAllByUserIdOrderByCreatedAtDesc(Long userId);

    List<OrderRecord> findAllByOrderByCreatedAtDesc();

    Optional<OrderRecord> findByRazorpayOrderId(String razorpayOrderId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from OrderRecord o where o.razorpayOrderId = :razorpayOrderId")
    Optional<OrderRecord> findByRazorpayOrderIdForUpdate(@Param("razorpayOrderId") String razorpayOrderId);

    Optional<OrderRecord> findByRazorpayPaymentId(String razorpayPaymentId);

    boolean existsByRazorpayOrderIdOrRazorpayPaymentId(
            String razorpayOrderId,
            String razorpayPaymentId);
}

