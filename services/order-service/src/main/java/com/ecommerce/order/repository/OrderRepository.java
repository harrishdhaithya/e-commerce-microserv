package com.ecommerce.order.repository;

import com.ecommerce.order.api.dto.OrderSummaryResponse;
import com.ecommerce.order.domain.Order;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface OrderRepository extends JpaRepository<Order, Long> {

    Optional<Order> findByPublicId(UUID publicId);

    /**
     * A customer's orders, newest first, with the units in each.
     *
     * <p>Counted in the query: loading whole orders for a list would fetch the lines of each
     * one separately. The id settles ties, or an order could appear on two pages.
     */
    @Query(value = """
            select new com.ecommerce.order.api.dto.OrderSummaryResponse(
                o.publicId, o.orderNumber, o.status, o.total, o.currency,
                (select sum(i.quantity) from OrderItem i where i.order = o), o.placedAt)
            from Order o
            where o.customerId = :customerId
            order by o.placedAt desc, o.id desc""",
            countQuery = "select count(o) from Order o where o.customerId = :customerId")
    Page<OrderSummaryResponse> findSummaries(@Param("customerId") String customerId, Pageable page);
}
