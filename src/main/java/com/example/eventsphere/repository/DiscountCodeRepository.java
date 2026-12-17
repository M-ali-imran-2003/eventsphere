package com.example.eventsphere.repository;

import com.example.eventsphere.entity.DiscountCode;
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
public interface DiscountCodeRepository extends JpaRepository<DiscountCode, UUID> {
   List<DiscountCode> findByEventId(UUID eventId);
   Optional<DiscountCode> findByIdAndEventId(UUID id, UUID eventId);
   boolean existsByCodeAndEventId(String code, UUID eventId); // Prevents duplicate codes!
   Optional<DiscountCode> findByCodeAndEventId(String code, UUID eventId);

   @Lock(LockModeType.PESSIMISTIC_WRITE)
   @Query("SELECT d FROM DiscountCode d WHERE d.code = :code AND d.eventId = :eventId")
   Optional<DiscountCode> findForUpdateByCode(@Param("code") String code, @Param("eventId") UUID eventId);

   @Lock(LockModeType.PESSIMISTIC_WRITE)
   @Query("SELECT d FROM DiscountCode d WHERE d.id = :id")
   Optional<DiscountCode> findForUpdateById(@Param("id") UUID id);
}

