package com.ecommerce.order.service;

import com.ecommerce.common.web.PagedResponse;
import com.ecommerce.common.web.ResourceNotFoundException;
import com.ecommerce.order.api.dto.OrderResponse;
import com.ecommerce.order.api.dto.OrderSummaryResponse;
import com.ecommerce.order.domain.Order;
import com.ecommerce.order.repository.OrderRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;
import java.util.function.Function;

/**
 * Reading orders. Calls no other service: an order holds copies of everything it shows.
 *
 * <p>Responses are built inside the transaction, because the lines and the history load
 * lazily and {@code open-in-view} is off.
 */
@Service
public class OrderQueryService {

    private final OrderRepository orders;

    public OrderQueryService(OrderRepository orders) {
        this.orders = orders;
    }

    /**
     * One order, for its owner or an admin.
     *
     * @param customerId the caller, from the token and never from a parameter
     * @throws AccessDeniedException if it belongs to somebody else, which becomes a 403
     */
    @PreAuthorize("hasRole('CUSTOMER')")
    @Transactional(readOnly = true)
    public OrderResponse get(UUID id, String customerId, boolean admin) {
        Order order = orders.findByPublicId(id)
                .orElseThrow(() -> ResourceNotFoundException.of("Order", id));
        if (!admin && !order.getCustomerId().equals(customerId)) {
            throw new AccessDeniedException("Not your order");
        }
        return OrderResponse.from(order);
    }

    /** The caller's own orders, newest first, for an admin too. */
    @PreAuthorize("hasRole('CUSTOMER')")
    @Transactional(readOnly = true)
    public PagedResponse<OrderSummaryResponse> list(String customerId, int page, int size) {
        return PagedResponse.from(
                orders.findSummaries(customerId, PageRequest.of(page, size)), Function.identity());
    }
}
