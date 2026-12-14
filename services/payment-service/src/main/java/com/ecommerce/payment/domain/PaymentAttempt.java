package com.ecommerce.payment.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * One interaction with the gateway. Append-only: never updated, never deleted.
 *
 * <p>Holds a plain {@code payment_id} rather than a {@code @ManyToOne Payment}. The
 * relationship is only ever navigated one way — show me this payment's attempts — and
 * a bare id keeps writing an attempt from costing an entity load.
 */
@Entity
@Table(name = "payment_attempts")
public class PaymentAttempt {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "payment_id", nullable = false, updatable = false)
    private Long paymentId;

    @Column(name = "attempt_number", nullable = false, updatable = false)
    private int attemptNumber;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 20)
    private AttemptOperation operation;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 20)
    private AttemptOutcome outcome;

    @Column(name = "decline_reason", updatable = false, length = 100)
    private String declineReason;

    @Column(name = "gateway_reference", updatable = false, length = 64)
    private String gatewayReference;

    @Column(name = "correlation_id", updatable = false, length = 36)
    private String correlationId;

    @Column(name = "attempted_at", nullable = false, updatable = false)
    private Instant attemptedAt;

    protected PaymentAttempt() {
        // Required by JPA.
    }

    public PaymentAttempt(Long paymentId, int attemptNumber, AttemptOperation operation,
                          AttemptOutcome outcome, String declineReason,
                          String gatewayReference, String correlationId) {
        this.paymentId = paymentId;
        this.attemptNumber = attemptNumber;
        this.operation = operation;
        this.outcome = outcome;
        this.declineReason = declineReason;
        this.gatewayReference = gatewayReference;
        this.correlationId = correlationId;
    }

    @PrePersist
    void onCreate() {
        if (attemptedAt == null) {
            attemptedAt = Instant.now();
        }
    }

    public Long getId() {
        return id;
    }

    public Long getPaymentId() {
        return paymentId;
    }

    public int getAttemptNumber() {
        return attemptNumber;
    }

    public AttemptOperation getOperation() {
        return operation;
    }

    public AttemptOutcome getOutcome() {
        return outcome;
    }

    public String getDeclineReason() {
        return declineReason;
    }

    public String getGatewayReference() {
        return gatewayReference;
    }

    public String getCorrelationId() {
        return correlationId;
    }

    public Instant getAttemptedAt() {
        return attemptedAt;
    }
}
