package com.ecommerce.order.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.math.BigDecimal;

/**
 * One line of an order.
 *
 * <p>The name and price are copies, and unlike a cart's snapshots they are never
 * refreshed. A product renamed, repriced or discontinued must not change what an old
 * order says was bought.
 */
@Entity
@Table(name = "order_items")
public class OrderItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false, updatable = false)
    private Order order;

    /** catalog-service's public id. Opaque here; the product may no longer exist. */
    @Column(name = "product_id", nullable = false, updatable = false, length = 36)
    private String productId;

    @Column(nullable = false, updatable = false, length = 64)
    private String sku;

    @Column(name = "product_name", nullable = false, updatable = false, length = 200)
    private String productName;

    @Column(name = "unit_price", nullable = false, updatable = false, precision = 19, scale = 4)
    private BigDecimal unitPrice;

    @Column(nullable = false, updatable = false)
    private int quantity;

    @Column(name = "line_total", nullable = false, updatable = false, precision = 19, scale = 4)
    private BigDecimal lineTotal;

    protected OrderItem() {
        // Required by JPA.
    }

    public OrderItem(String productId, String sku, String productName,
                     BigDecimal unitPrice, int quantity) {
        if (quantity < 1) {
            throw new IllegalArgumentException("Quantity must be at least 1");
        }
        this.productId = productId;
        this.sku = sku;
        this.productName = productName;
        this.unitPrice = Money.nonNegative(unitPrice, "Unit price");
        this.quantity = quantity;
        this.lineTotal = this.unitPrice.multiply(BigDecimal.valueOf(quantity));
    }

    /** Called once, by the {@link Order} that takes this line. */
    void attachTo(Order owner) {
        if (order != null) {
            throw new IllegalStateException("This line already belongs to an order");
        }
        this.order = owner;
    }

    public Long getId() {
        return id;
    }

    public String getProductId() {
        return productId;
    }

    public String getSku() {
        return sku;
    }

    public String getProductName() {
        return productName;
    }

    public BigDecimal getUnitPrice() {
        return unitPrice;
    }

    public int getQuantity() {
        return quantity;
    }

    public BigDecimal getLineTotal() {
        return lineTotal;
    }
}
