package com.ecommerce.order.domain;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * One customer's order: its lines, its totals and its history. The aggregate.
 *
 * <p>Everything except the status is fixed when the order is placed, because an order
 * records what was agreed at that moment. The columns say so with
 * {@code updatable = false}.
 */
@Entity
@Table(name = "orders")
public class Order {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /**
     * Assigned in the constructor, not at {@code @PrePersist} as in payment-service, so an
     * order can be named to other services whether or not it has been saved.
     */
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "public_id", nullable = false, updatable = false, length = 36)
    private UUID publicId;

    @Column(name = "order_number", nullable = false, updatable = false, length = 20)
    private String orderNumber;

    /** Keycloak's {@code sub}. */
    @Column(name = "customer_id", nullable = false, updatable = false, length = 36)
    private String customerId;

    /** Copied, so that a later change of email does not rewrite the order. */
    @Column(name = "customer_email", nullable = false, updatable = false, length = 320)
    private String customerEmail;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private OrderStatus status;

    @Column(nullable = false, updatable = false, length = 3)
    private String currency;

    @Column(nullable = false, updatable = false, precision = 19, scale = 4)
    private BigDecimal subtotal;

    @Column(name = "shipping_cost", nullable = false, updatable = false, precision = 19, scale = 4)
    private BigDecimal shippingCost;

    @Column(name = "tax_amount", nullable = false, updatable = false, precision = 19, scale = 4)
    private BigDecimal taxAmount;

    /** Stored, not derived: it is what the customer was charged, whatever the rules become. */
    @Column(nullable = false, updatable = false, precision = 19, scale = 4)
    private BigDecimal total;

    @Embedded
    private ShippingAddress shippingAddress;

    /**
     * In microseconds, which is what the column keeps. {@code Instant.now()} is finer on
     * Linux, and the answer to placing an order would then differ from reading it back.
     */
    @Column(name = "placed_at", nullable = false, updatable = false)
    private Instant placedAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(nullable = false)
    private int version;

    /**
     * No {@code REMOVE} in either cascade, and no orphan removal. Orders and their
     * history are records, so deleting one should fail on the foreign keys rather than
     * quietly take the audit trail with it.
     */
    @OneToMany(mappedBy = "order", cascade = {CascadeType.PERSIST, CascadeType.MERGE})
    @OrderBy("id ASC")
    private List<OrderItem> items = new ArrayList<>();

    /**
     * The history, by id. Two events can share a timestamp, and timestamp order is then
     * undefined. {@code MERGE} matters: without it, saving a detached order that has
     * changed status fails, because its new event is never attached to the merged order.
     */
    @OneToMany(mappedBy = "order", cascade = {CascadeType.PERSIST, CascadeType.MERGE})
    @OrderBy("id ASC")
    private List<OrderEvent> events = new ArrayList<>();

    protected Order() {
        // Required by JPA.
    }

    /**
     * Places an order.
     *
     * <p>Refuses what the database would refuse. Here it is an
     * {@link IllegalArgumentException}, which becomes a 400; a constraint violation would
     * surface as a 500.
     */
    public Order(String customerId, String customerEmail, String currency,
                 ShippingAddress shippingAddress, List<OrderItem> lines,
                 BigDecimal shippingCost, BigDecimal taxAmount) {
        requireDistinctProducts(lines);

        this.shippingCost = Money.nonNegative(shippingCost, "Shipping cost");
        this.taxAmount = Money.nonNegative(taxAmount, "Tax");
        this.subtotal = lines.stream()
                .map(OrderItem::getLineTotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        this.total = subtotal.add(this.shippingCost).add(this.taxAmount);
        if (total.signum() == 0) {
            throw new IllegalArgumentException("An order total must be greater than zero");
        }

        this.publicId = UUID.randomUUID();
        this.customerId = customerId;
        this.customerEmail = customerEmail;
        this.currency = currency;
        this.shippingAddress = shippingAddress;
        this.placedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        this.updatedAt = placedAt;
        this.orderNumber = OrderNumbers.next(placedAt);

        for (OrderItem line : lines) {
            line.attachTo(this);
            items.add(line);
        }
        this.status = OrderStatus.PENDING;
        events.add(new OrderEvent(this, null, status, OrderEventType.ORDER_PLACED, null, placedAt));
    }

    private static void requireDistinctProducts(List<OrderItem> lines) {
        if (lines == null || lines.isEmpty()) {
            throw new IllegalArgumentException("An order needs at least one line");
        }
        Set<String> seen = new HashSet<>();
        for (OrderItem line : lines) {
            if (!seen.add(line.getProductId())) {
                throw new IllegalArgumentException(
                        "Product " + line.getProductId() + " appears on more than one line");
            }
        }
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    /**
     * Moves to {@code next} and records why, or throws and changes nothing.
     *
     * <p>The only way to change the status and, after creation, the only way to add an
     * event, so neither can exist without the other. It does not check that
     * {@code eventType} suits {@code next}; the caller is responsible for that.
     */
    public void transitionTo(OrderStatus next, OrderEventType eventType, String detail) {
        if (!status.canMoveTo(next)) {
            throw new IllegalOrderTransitionException(publicId, status, next);
        }
        events.add(new OrderEvent(this, status, next, eventType, detail, Instant.now()));
        this.status = next;
    }

    public Long getId() {
        return id;
    }

    public UUID getPublicId() {
        return publicId;
    }

    public String getOrderNumber() {
        return orderNumber;
    }

    public String getCustomerId() {
        return customerId;
    }

    public String getCustomerEmail() {
        return customerEmail;
    }

    public OrderStatus getStatus() {
        return status;
    }

    public String getCurrency() {
        return currency;
    }

    public BigDecimal getSubtotal() {
        return subtotal;
    }

    public BigDecimal getShippingCost() {
        return shippingCost;
    }

    public BigDecimal getTaxAmount() {
        return taxAmount;
    }

    public BigDecimal getTotal() {
        return total;
    }

    public ShippingAddress getShippingAddress() {
        return shippingAddress;
    }

    /** Read-only: the lines are fixed when the order is placed. */
    public List<OrderItem> getItems() {
        return Collections.unmodifiableList(items);
    }

    /** Oldest first, and read-only: {@link #transitionTo} is how the history grows. */
    public List<OrderEvent> getEvents() {
        return Collections.unmodifiableList(events);
    }

    public Instant getPlacedAt() {
        return placedAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public int getVersion() {
        return version;
    }
}
