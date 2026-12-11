package com.example.eventsphere.repository;

import com.example.eventsphere.entity.Order;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@Repository
public interface OrderRepository extends JpaRepository<Order, UUID> {
    List<Order> findByEventId(UUID eventId);

    List<Order> findByBuyerId(UUID buyerId);

    // Revenue of successful payments for one event (live SALE message). Null when there are no orders.
    @Query("SELECT SUM(o.totalAmount) FROM Order o WHERE o.eventId = :eventId AND o.paymentStatus = 'SUCCESS'")
    BigDecimal sumRevenueByEventId(@Param("eventId") UUID eventId);
}