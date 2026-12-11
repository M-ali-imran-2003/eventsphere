package com.example.eventsphere.repository;

import com.example.eventsphere.entity.AttendeeTicket;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface AttendeeTicketRepository extends JpaRepository<AttendeeTicket, UUID> {

    Optional<AttendeeTicket> findByQrCodeHash(String qrCodeHash);

    // Fetches all tickets where this user is the assigned attendee
    List<AttendeeTicket> findByAssignedEmail(String email);

    Optional<List<AttendeeTicket>> findByOrderId(UUID orderId);

    @Query(
            "SELECT DISTINCT t.assignedEmail FROM AttendeeTicket t " +
                    "JOIN Order o ON t.orderId = o.id " +
                    "WHERE o.eventId = :eventId AND o.paymentStatus = 'SUCCESS'"
    )
    List<String> findDistinctEmailsByEventId(@Param("eventId") UUID eventId);

    @Query("SELECT t FROM AttendeeTicket t " +
            "JOIN Order o ON t.orderId = o.id " +
            "WHERE o.eventId = :eventId")
    List<AttendeeTicket> findAllTicketsByEventId(@Param("eventId") UUID eventId);

    Optional<AttendeeTicket> findByTicketReference(String ticketReference);

    // Tickets of successfully paid orders for one event (live check-in counter).
    @Query("SELECT COUNT(t) FROM AttendeeTicket t JOIN Order o ON t.orderId = o.id " +
            "WHERE o.eventId = :eventId AND o.paymentStatus = 'SUCCESS'")
    long countIssuedByEventId(@Param("eventId") UUID eventId);

    @Query("SELECT COUNT(t) FROM AttendeeTicket t JOIN Order o ON t.orderId = o.id " +
            "WHERE o.eventId = :eventId AND o.paymentStatus = 'SUCCESS' AND t.isCheckedIn = true")
    long countCheckedInByEventId(@Param("eventId") UUID eventId);

    @Query(
            "SELECT t FROM AttendeeTicket t JOIN Order o ON t.orderId = o.id " +
                    "WHERE o.eventId = :eventId AND t.assignedEmail = :email AND o.paymentStatus = 'SUCCESS'"
    )
    List<AttendeeTicket> findByEventIdAndAssignedEmail(
            @Param("eventId") UUID eventId,
            @Param("email") String email);
}
