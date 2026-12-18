package com.example.eventsphere.repository;

import com.example.eventsphere.entity.PaymentAccount;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PaymentAccountRepository extends JpaRepository<PaymentAccount, UUID> {

    Optional<PaymentAccount> findByOrganizationIdAndActiveTrue(UUID organizationId);

    boolean existsByOrganizationIdAndActiveTrue(UUID organizationId);

    List<PaymentAccount> findByOrganizationId(UUID organizationId);

    @Query(value = "SELECT gateway_id FROM payment_gateways WHERE gateway_name = 'SAFEPAY'", nativeQuery = true)
    Optional<UUID> findSafepayGatewayId();

    @Query("SELECT COUNT(t) FROM TicketTier t, Event e WHERE t.eventId = e.id AND e.organizationId = :orgId " +
            "AND e.status = com.example.eventsphere.enums.EventStatus.PUBLISHED AND t.price > 0")
    long countPublishedPaidTiers(@Param("orgId") UUID organizationId);
}
