package com.ecommerce.payment.repository;

import com.ecommerce.payment.domain.Payment;
import com.ecommerce.payment.domain.PaymentStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface PaymentRepository extends JpaRepository<Payment, Long> {

    Optional<Payment> findByPublicId(UUID publicId);

    Optional<Payment> findByOrderId(String orderId);

    /**
     * The idempotency lookup.
     *
     * <p>Checked before anything else on the authorize path, so a caller retrying a
     * request whose response it never saw gets the original outcome back instead of a
     * conflict — and the gateway is not called a second time.
     */
    Optional<Payment> findByIdempotencyKey(String idempotencyKey);

    Page<Payment> findByStatus(PaymentStatus status, Pageable pageable);
}
