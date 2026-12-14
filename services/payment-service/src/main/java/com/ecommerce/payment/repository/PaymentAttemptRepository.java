package com.ecommerce.payment.repository;

import com.ecommerce.payment.domain.PaymentAttempt;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface PaymentAttemptRepository extends JpaRepository<PaymentAttempt, Long> {

    /**
     * Oldest first: the attempt log is read as a story, not a set.
     *
     * <p>Ordered by id rather than {@code attempted_at}. Two attempts can share a
     * millisecond — a retry after a fast decline routinely does — and timestamp order
     * is then undefined, which makes the log read differently on each query. The
     * identity column is monotonic, so it is the only stable answer.
     */
    List<PaymentAttempt> findByPaymentIdOrderByIdAsc(Long paymentId);

    int countByPaymentId(Long paymentId);
}
