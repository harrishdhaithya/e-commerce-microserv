package com.ecommerce.payment.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * One payment for one order. The aggregate.
 *
 * <p>Money is {@link BigDecimal} on {@code NUMERIC(19,4)} throughout — never a double,
 * whose rounding error is a real defect the moment anyone sums a column.
 */
@Entity
@Table(name = "payments")
public class Payment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "public_id", nullable = false, updatable = false, length = 36)
    private UUID publicId;

    @Column(name = "order_id", nullable = false, updatable = false, length = 36)
    private String orderId;

    /** Keycloak's {@code sub}, copied from the JWT at authorize time. */
    @Column(name = "customer_id", nullable = false, updatable = false, length = 36)
    private String customerId;

    @Column(name = "idempotency_key", nullable = false, updatable = false, length = 100)
    private String idempotencyKey;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private PaymentStatus status = PaymentStatus.PENDING;

    @Column(nullable = false, updatable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Column(nullable = false, updatable = false, length = 3)
    private String currency;

    @Column(name = "amount_captured", nullable = false, precision = 19, scale = 4)
    private BigDecimal amountCaptured = BigDecimal.ZERO;

    @Enumerated(EnumType.STRING)
    @Column(name = "method_type", nullable = false, length = 20)
    private MethodType methodType = MethodType.CARD;

    @Column(name = "method_last4", length = 4)
    private String methodLast4;

    @Column(name = "method_brand", length = 20)
    private String methodBrand;

    @Column(name = "gateway_reference", length = 64)
    private String gatewayReference;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(nullable = false)
    private int version;

    protected Payment() {
        // Required by JPA.
    }

    public Payment(String orderId, String customerId, String idempotencyKey,
                   BigDecimal amount, String currency, MethodType methodType) {
        this.orderId = orderId;
        this.customerId = customerId;
        this.idempotencyKey = idempotencyKey;
        this.amount = amount;
        this.currency = currency;
        this.methodType = methodType;
    }

    @PrePersist
    void onCreate() {
        if (publicId == null) {
            publicId = UUID.randomUUID();
        }
        Instant now = Instant.now();
        if (createdAt == null) {
            createdAt = now;
        }
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    /**
     * Moves to {@code next}, or throws.
     *
     * <p>Guarded rather than a setter. The states this forbids are the ones that
     * quietly corrupt money: capturing twice, voiding something already captured,
     * reviving a failed payment. Spelling the rule out in {@link PaymentStatus} and
     * enforcing it here means no caller can get it wrong by forgetting a check.
     */
    public void transitionTo(PaymentStatus next) {
        if (!status.canMoveTo(next)) {
            throw new IllegalPaymentTransitionException(publicId, status, next);
        }
        this.status = next;
    }

    /** Records a successful authorization and the provider reference that proves it. */
    public void markAuthorized(String gatewayReference, String brand, String last4) {
        transitionTo(PaymentStatus.AUTHORIZED);
        this.gatewayReference = gatewayReference;
        this.methodBrand = brand;
        this.methodLast4 = last4;
    }

    /**
     * Captures the full authorized amount.
     *
     * <p>Partial capture is out of scope: the order total is known at authorization
     * and does not change, so every capture here is for the whole amount.
     */
    public void markCaptured() {
        transitionTo(PaymentStatus.CAPTURED);
        this.amountCaptured = amount;
    }

    public void markVoided() {
        transitionTo(PaymentStatus.VOIDED);
    }

    public void markFailed() {
        transitionTo(PaymentStatus.FAILED);
    }

    public boolean isOwnedBy(String candidateCustomerId) {
        return customerId.equals(candidateCustomerId);
    }

    public Long getId() {
        return id;
    }

    public UUID getPublicId() {
        return publicId;
    }

    public String getOrderId() {
        return orderId;
    }

    public String getCustomerId() {
        return customerId;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public PaymentStatus getStatus() {
        return status;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public String getCurrency() {
        return currency;
    }

    public BigDecimal getAmountCaptured() {
        return amountCaptured;
    }

    public MethodType getMethodType() {
        return methodType;
    }

    public String getMethodLast4() {
        return methodLast4;
    }

    public String getMethodBrand() {
        return methodBrand;
    }

    public String getGatewayReference() {
        return gatewayReference;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public int getVersion() {
        return version;
    }
}
