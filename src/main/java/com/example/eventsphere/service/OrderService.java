package com.example.eventsphere.service;

import com.example.eventsphere.dto.MyOrdersResponse;
import com.example.eventsphere.dto.MyTicketResponse;
import com.example.eventsphere.dto.OrderSummaryResponse;
import com.example.eventsphere.entity.*;
import com.example.eventsphere.enums.AppStatus;
import com.example.eventsphere.enums.OrgRole;
import com.example.eventsphere.enums.PaymentStatus;
import com.example.eventsphere.mapper.GenericMapper;
import com.example.eventsphere.repository.*;
import com.example.eventsphere.utils.SecurityUtil;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

@Service
public class OrderService {

    private final UserRepository userRepository;
    private final OrderRepository orderRepository;
    private final TicketTierRepository tierRepository;
    private final AttendeeTicketRepository ticketRepository;
    private final EventRepository eventRepository;
    private final GenericMapper mapper;
    private final OrganizationMemberRepository organizationMemberRepository;
    private final OrganizationRepository organizationRepository;
    private final FileService fileService;
    private final CategoryRepository categoryRepository;
    private final SubEventRepository subEventRepository;
    private final TicketTierRepository ticketTierRepository;
    private final LandingPageRepository landingPageRepository;

    @Autowired
    public OrderService(UserRepository userRepository, OrderRepository orderRepository, TicketTierRepository tierRepository, AttendeeTicketRepository ticketRepository, EventRepository eventRepository, GenericMapper mapper, OrganizationMemberRepository organizationMemberRepository, OrganizationRepository organizationRepository, FileService fileService, CategoryRepository categoryRepository, SubEventRepository subEventRepository, TicketTierRepository ticketTierRepository, LandingPageRepository landingPageRepository) {
        this.userRepository = userRepository;
        this.orderRepository = orderRepository;
        this.tierRepository = tierRepository;
        this.ticketRepository = ticketRepository;
        this.eventRepository = eventRepository;
        this.mapper = mapper;
        this.organizationMemberRepository = organizationMemberRepository;
        this.organizationRepository = organizationRepository;
        this.fileService = fileService;
        this.categoryRepository = categoryRepository;
        this.subEventRepository = subEventRepository;
        this.ticketTierRepository = ticketTierRepository;
        this.landingPageRepository = landingPageRepository;
    }

    public List<OrderSummaryResponse> getEventOrders(UUID eventId) {

        User currentUser = SecurityUtil.getCurrentUser();
        if (currentUser == null) {
            throw new RuntimeException("Unauthorized. Please log in.");
        }
        verifyEventOwnership(eventId, currentUser);
        // One light query: only successful and refund-due orders, newest first
        List<OrderRepository.OrderListRow> rows = orderRepository.findOrderListRows(eventId,
                List.of(com.example.eventsphere.enums.PaymentStatus.SUCCESS,
                        com.example.eventsphere.enums.PaymentStatus.NEEDS_REFUND));

        // Only old orders can lack the details typed at checkout: load those accounts in ONE query
        Set<UUID> accountIds = rows.stream()
                .filter(r -> r.getBuyerId() != null && (r.getBuyerName() == null || r.getBuyerEmail() == null
                        || r.getBuyerCnic() == null || r.getBuyerPhone() == null))
                .map(OrderRepository.OrderListRow::getBuyerId)
                .collect(Collectors.toSet());
        Map<UUID, User> accounts = accountIds.isEmpty() ? Map.of()
                : userRepository.findAllById(accountIds).stream()
                .collect(Collectors.toMap(User::getId, u -> u));

        List<OrderSummaryResponse> responseList = new ArrayList<>(rows.size());
        for (OrderRepository.OrderListRow row : rows) {
            User account = row.getBuyerId() == null ? null : accounts.get(row.getBuyerId());
            responseList.add(OrderSummaryResponse.builder()
                    .orderId(row.getId())
                    .orderReference(row.getOrderReference())
                    .buyerName(first(row.getBuyerName(), account == null ? null : account.getName()))
                    .buyerEmail(first(row.getBuyerEmail(), account == null ? null : account.getEmail()))
                    .buyerPhone(first(row.getBuyerPhone(), account == null ? null : account.getPhoneNo()))
                    .buyerCnic(first(row.getBuyerCnic(), account == null ? null : account.getCnic()))
                    .totalAmount(row.getTotalAmount())
                    .paymentStatus(row.getPaymentStatus().name())
                    .createdAt(row.getCreatedAt())
                    .build());
        }
        return responseList; // already newest first
    }


    public List<MyOrdersResponse> getMyOrders() {
        User user = userRepository.findByUsername(Objects.requireNonNull(SecurityUtil.getCurrentUser()).getUsername())
                .orElseThrow(() -> new RuntimeException("User Not Found"));

        List<Order> orders = orderRepository.findByBuyerId(user.getId());
        if (orders.isEmpty()) return List.of();

        // 1. Extract unique Event IDs
        Set<UUID> eventIds = orders.stream().map(Order::getEventId).collect(Collectors.toSet());

        // 2. Bulk fetch Events
        Map<UUID, Event> eventMap = eventRepository.findAllById(eventIds).stream()
                .collect(Collectors.toMap(Event::getId, event -> event));

        // 3. Map to DTO
        return orders.stream()
                .filter(o -> o.getPaymentStatus() == PaymentStatus.SUCCESS)
                .map(order -> {
                    Event event = eventMap.get(order.getEventId());
                    if (event == null) return null;

                    return MyOrdersResponse.builder()
                            .orderId(order.getId())
                            .orderReference(order.getOrderReference())
                            .eventName(event.getTitle())
                            .totalAmount(order.getTotalAmount())
                            .paymentStatus(order.getPaymentStatus())
                            .createdAt(order.getCreatedAt())
                            .build();
                })
                .filter(Objects::nonNull)
                .sorted(Comparator.comparing(MyOrdersResponse::getCreatedAt))
                .toList();
    }

    private static String first(String preferred, String fallback) {
        if (preferred != null) return preferred;
        return fallback != null ? fallback : "Unknown";
    }



    private void verifyEventOwnership(UUID eventId, User user) {
        Event event = eventRepository.findById(eventId)
                .orElseThrow(() -> new RuntimeException("Event not found."));

        Organization org = organizationRepository.findById(event.getOrganizationId())
                .orElseThrow(() -> new RuntimeException("Organization not found"));

        if(!org.getStatus().equals(AppStatus.ACTIVE)) {
            throw new RuntimeException("Organization is not active");
        }

        OrganizationMember member = organizationMemberRepository
                .findByOrganizationIdAndUserId(org.getId(), user.getId())
                .orElseThrow(() -> new RuntimeException("Access denied."));

        // Order and revenue data is OWNER-only; TEAM_MEMBERs can view events and check in tickets.
        if (member.getRole() != OrgRole.OWNER) {
            throw new RuntimeException("Only Organization Owners can view orders.");
        }
    }
}
