package com.example.eventsphere.repository;

import com.example.eventsphere.entity.TicketTier;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface TicketTierRepository extends JpaRepository<TicketTier,UUID> {

    List<TicketTier> findByEventId(UUID eventId);

    boolean existsByEventIdAndTierNameIgnoreCase(UUID eventId, String tierName);

    // SELECT ... FOR UPDATE: a second checkout buying from the same tier waits until the first one commits,
    // so the last tickets can never be sold twice.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM TicketTier t WHERE t.id = :id")
    Optional<TicketTier> findByIdForUpdate(@Param("id") UUID id);
}