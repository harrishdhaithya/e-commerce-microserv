package com.ecommerce.order.domain;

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
import jakarta.persistence.Table;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * One status change. Append-only: never updated, never deleted.
 *
 * <p>Belongs to the {@link Order} aggregate, unlike payment-service's
 * {@code PaymentAttempt}, which holds a bare id. An attempt may be logged without the
 * payment changing; an order event <em>is</em> the change. The constructor is
 * package-private so that only {@link Order} can create one.
 */
@Entity
@Table(name = "order_events")
public class OrderEvent {

    static final int MAX_DETAIL_LENGTH = 1000;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false, updatable = false)
    private Order order;

    /** Null for the creation event: there was no status before it. */
    @Enumerated(EnumType.STRING)
    @Column(name = "from_status", updatable = false, length = 20)
    private OrderStatus fromStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "to_status", nullable = false, updatable = false, length = 20)
    private OrderStatus toStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "event_type", nullable = false, updatable = false, length = 50)
    private OrderEventType eventType;

    @Column(updatable = false, length = MAX_DETAIL_LENGTH)
    private String detail;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    protected OrderEvent() {
        // Required by JPA.
    }

    OrderEvent(Order order, OrderStatus fromStatus, OrderStatus toStatus,
               OrderEventType eventType, String detail, Instant occurredAt) {
        this.order = order;
        this.fromStatus = fromStatus;
        this.toStatus = toStatus;
        this.eventType = eventType;
        this.detail = truncate(detail);
        // What the column keeps; see Order.placedAt.
        this.occurredAt = occurredAt.truncatedTo(ChronoUnit.MICROS);
    }

    /**
     * Cuts the detail to fit its column. It often carries another service's error text,
     * and an overlong message must not roll back the transition it describes.
     */
    private static String truncate(String detail) {
        return detail == null || detail.length() <= MAX_DETAIL_LENGTH
                ? detail
                : detail.substring(0, MAX_DETAIL_LENGTH);
    }

    public Long getId() {
        return id;
    }

    public OrderStatus getFromStatus() {
        return fromStatus;
    }

    public OrderStatus getToStatus() {
        return toStatus;
    }

    public OrderEventType getEventType() {
        return eventType;
    }

    public String getDetail() {
        return detail;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }
}
