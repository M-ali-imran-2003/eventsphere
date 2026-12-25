package com.example.eventsphere.service;


import com.example.eventsphere.dto.*;
import com.example.eventsphere.entity.*;
import com.example.eventsphere.enums.*;
import com.example.eventsphere.mapper.GenericMapper;
import com.example.eventsphere.repository.*;
import com.example.eventsphere.utils.LocationUtil;
import com.example.eventsphere.utils.SecurityUtil;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.example.eventsphere.event.EventReminderEvent;
import com.example.eventsphere.event.RagIndexRequestedEvent;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

import java.util.UUID;

@Slf4j
@Service
public class EventService {

    private final ApplicationEventPublisher eventPublisher;
    private final PaymentAccountRepository paymentAccountRepository;
    private final EventRepository eventRepository;
    private final UserRepository userRepository;
    private final OrderRepository orderRepository;
    private final EmailBroadcastHistoryRepository emailBroadcastHistoryRepository;
    private final GenericMapper mapper;
    private final OrganizationMemberRepository organizationMemberRepository;
    private final OrganizationRepository organizationRepository;
    private final FileService fileService;
    private final AttendeeTicketRepository attendeeTicketRepository;
    private final CategoryRepository categoryRepository;
    private final SubEventRepository subEventRepository;
    private final TicketTierRepository ticketTierRepository;
    private final DiscountCodeRepository discountCodeRepository;
    private final LandingPageRepository landingPageRepository;
    private final EmailService emailService;
    private final SponsorRepository sponsorRepository;
    private final ObjectMapper objectMapper = new ObjectMapper();


    @Autowired
    public EventService(EventRepository eventRepository, UserRepository userRepository, OrderRepository orderRepository, EmailBroadcastHistoryRepository emailBroadcastHistoryRepository, GenericMapper mapper, OrganizationMemberRepository organizationMemberRepository, OrganizationRepository organizationRepository, FileService fileService, AttendeeTicketRepository attendeeTicketRepository, CategoryRepository categoryRepository, SubEventRepository subEventRepository, TicketTierRepository ticketTierRepository, DiscountCodeRepository discountCodeRepository, LandingPageRepository landingPageRepository, EmailService emailService, SponsorRepository sponsorRepository , ApplicationEventPublisher eventPublisher, PaymentAccountRepository paymentAccountRepository) {
        this.eventRepository = eventRepository;
        this.userRepository = userRepository;
        this.orderRepository = orderRepository;
        this.emailBroadcastHistoryRepository = emailBroadcastHistoryRepository;
        this.mapper = mapper;
        this.organizationMemberRepository = organizationMemberRepository;
        this.organizationRepository = organizationRepository;
        this.fileService = fileService;
        this.attendeeTicketRepository = attendeeTicketRepository;
        this.categoryRepository = categoryRepository;
        this.subEventRepository = subEventRepository;
        this.ticketTierRepository = ticketTierRepository;
        this.discountCodeRepository = discountCodeRepository;
        this.landingPageRepository = landingPageRepository;
        this.emailService = emailService;
        this.sponsorRepository = sponsorRepository;
        this.eventPublisher = eventPublisher;
        this.paymentAccountRepository = paymentAccountRepository;
    }

    // =========================================================
    // RAG ADDED: Request a background re-index only when the
    // event is already published and has a valid landing-page slug.
    // The actual indexing is handled by RagIndexListener after commit.
    // IMPORTANT: this method is at CLASS LEVEL, not inside the constructor.
    // =========================================================
    private void requestRagReindexIfPublished(UUID eventId) {
        Event event = eventRepository.findById(eventId).orElse(null);

        // Draft/unpublished events do not need public chatbot knowledge.
        if (event == null || !EventStatus.PUBLISHED.equals(event.getStatus())) {
            return;
        }
        log.info(
                "Queueing RAG reindex for Event ID: {}",
                eventId
        );

        eventPublisher.publishEvent(
                new RagIndexRequestedEvent(
                        eventId
                )
        );

        landingPageRepository.findByEventId(eventId)
                .map(LandingPage::getSlug)
                .filter(slug -> !slug.isBlank())
                .ifPresent(slug -> {
                    log.info("Queueing RAG reindex for Event ID: {} | slug: {}", eventId, slug);
                    eventPublisher.publishEvent(new RagIndexRequestedEvent(eventId));
                });
    }

    private void validateThemeConfig(String jsonString) {
        try {
            JsonNode rootNode = objectMapper.readTree(jsonString);

            if (!rootNode.has("templateName")) {
                throw new RuntimeException("Invalid payload: Missing required 'templateName' key.");
            }

            String requestedTemplate = rootNode.get("templateName").asText();

            // THE FIX: Try to map the string directly to the Enum
            try {
                TemplateType.valueOf(requestedTemplate);
            } catch (IllegalArgumentException e) {
                throw new RuntimeException("Security Error: Invalid template selection.");
            }

        } catch (JsonProcessingException e) {
            log.error("Failed to parse theme config JSON: {}", jsonString);
            throw new RuntimeException("Malformed JSON string. Check your quotes and formatting.");
        }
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


        if (member.getRole() != OrgRole.OWNER) {
            throw new RuntimeException("Only Organization Owners can manage.");
        }
    }

    //Events
    public List<EventListDTO> getAllEventsForAdmin(){
        return mapper.mapList(eventRepository.findAll(),EventListDTO.class);
    }

    public EventDTO getEventByIdForAdmin(UUID id){

        return eventRepository.findEventDetailsById(id).orElseThrow(()-> new RuntimeException("Event Not Found With ID: "+ id));

    }
// kashan Add
    public String getEventSlugById(
            UUID eventId
    ) {

        LandingPage landingPage =
                landingPageRepository
                        .findByEventId(eventId)
                        .orElseThrow(
                                () -> new RuntimeException(
                                        "Landing page not found."
                                )
                        );

        return landingPage.getSlug();
    }

    public PublicEventResponse getPublicEventDetailsByEventId(
            UUID eventId
    ) {

        String slug =
                getEventSlugById(eventId);

        return getPublicEventDetails(
                slug
        );
    }

    public List<EventMapMarkerDTO> getAllEventsLocation(){

        return eventRepository.findAllEventLocationsForMap();

    }

    public EventDTO findEvent(UUID eventId){
        User currentUser = SecurityUtil.getCurrentUser();
        if (currentUser == null) {
            throw new RuntimeException("Unauthorized. Please log in.");
        }

        Event event = eventRepository.findById(eventId).orElseThrow(() -> new RuntimeException("Event not found"));

        Organization org = organizationRepository.findById(event.getOrganizationId())
                .orElseThrow(() -> new RuntimeException("Organization not found"));

        if(!org.getStatus().equals(AppStatus.ACTIVE)) {
            throw new RuntimeException("Organization is not active");
        }

        OrganizationMember member = organizationMemberRepository.findByOrganizationIdAndUserId(event.getOrganizationId(), currentUser.getId())
                .orElseThrow(() -> new RuntimeException("You do not have access to this organization."));


        return eventRepository.findEventDetailsById(eventId).orElseThrow(() -> new RuntimeException("Event not found"));

    }

    public List<EventDTO> getCurrentOrganizationEvents(UUID organizationId){

        User currentUser = SecurityUtil.getCurrentUser();
        if (currentUser == null) {
            throw new RuntimeException("Unauthorized. Please log in.");
        }

        Organization org = organizationRepository.findById(organizationId)
                .orElseThrow(() -> new RuntimeException("Organization not found"));

        if(!org.getStatus().equals(AppStatus.ACTIVE)) {
            throw new RuntimeException("Organization is not active");
        }

        OrganizationMember member = organizationMemberRepository.findByOrganizationIdAndUserId(organizationId, currentUser.getId())
                .orElseThrow(() -> new RuntimeException("You do not have access to this organization."));

        return eventRepository.findCurrentOrganizationEvents(organizationId);
    }

    @Transactional
    public void createDraftEvent(UUID organizationId, CreateEventRequest request) {
        User currentUser = SecurityUtil.getCurrentUser();
        if (currentUser == null) {
            throw new RuntimeException("Unauthorized. Please log in.");
        }

        Organization org = organizationRepository.findById(organizationId)
                .orElseThrow(() -> new RuntimeException("Organization not found"));

        if(!org.getStatus().equals(AppStatus.ACTIVE)) {
            throw new RuntimeException("Organization is not active");
        }

        // SECURITY CHECK 1: Ensure the user belongs to this organization
        // (If you add 'MANAGER' roles later, you can expand this check)
        OrganizationMember member = organizationMemberRepository.findByOrganizationIdAndUserId(organizationId, currentUser.getId())
                .orElseThrow(() -> new RuntimeException("You do not have access to this organization."));

        if (member.getRole() != OrgRole.OWNER) {
            log.warn("SECURITY ALERT: User {} attempted to create an event without OWNER permissions.", currentUser.getId());
            throw new RuntimeException("Only Organization Owners can create new events.");
        }

        // SECURITY CHECK 2: Validate the Category exists
        if (!categoryRepository.existsById(request.getCategoryId())) {
            throw new RuntimeException("The selected category does not exist.");
        }

        // SECURITY CHECK 3: Prevent duplicate event names in the same organization
        if (eventRepository.existsByTitleAndOrganizationId(request.getTitle(), organizationId)) {
            throw new RuntimeException("An event with this title already exists in your organization.");
        }

        // VALIDATION: Ensure End Date is after Start Date
        if (request.getEndDatetime().isBefore(request.getStartDatetime())) {
            throw new RuntimeException("Event end time cannot be before the start time.");
        }

        // Create the Event shell
        Event newEvent = new Event();
        newEvent.setOrganizationId(organizationId);
        newEvent.setCategoryId(request.getCategoryId());
        newEvent.setTitle(request.getTitle());
        newEvent.setStartDateTime(request.getStartDatetime());
        newEvent.setEndDateTime(request.getEndDatetime());

        // System defaults for a brand new event
        newEvent.setStatus(EventStatus.DRAFT); // Keeping it as a Draft
        newEvent.setCreatedBy(currentUser.getId());
        newEvent.setModifiedBy(currentUser.getId());

        Event savedEvent = eventRepository.save(newEvent);
        log.info("Draft Event '{}' created successfully by User ID: {}", savedEvent.getTitle(), currentUser.getId());

    }

    @Transactional
    public void updateEventDetails(UUID eventId, UpdateEventRequest request) {
        User currentUser = SecurityUtil.getCurrentUser();
        if (currentUser == null) {
            throw new RuntimeException("Unauthorized. Please log in.");
        }

        // 1. Fetch the Event
        Event event = eventRepository.findById(eventId)
                .orElseThrow(() -> new RuntimeException("Event not found."));

        // 2. SECURITY CHECK: Verify they own the Organization that owns this Event
        OrganizationMember member = organizationMemberRepository
                .findByOrganizationIdAndUserId(event.getOrganizationId(), currentUser.getId())
                .orElseThrow(() -> new RuntimeException("You do not have access to this organization."));

        Organization org = organizationRepository.findById(event.getOrganizationId())
                .orElseThrow(() -> new RuntimeException("Organization not found"));

        if(!org.getStatus().equals(AppStatus.ACTIVE)) {
            throw new RuntimeException("Organization is not active");
        }

        if (member.getRole() != OrgRole.OWNER) {
            throw new RuntimeException("Only Organization Owners can edit events.");
        }

        // 3. Update Core Fields (With Validation)
        if (request.getTitle() != null && !request.getTitle().isBlank()) {
            // Prevent renaming to an existing event's title
            if (!event.getTitle().equals(request.getTitle()) &&
                    eventRepository.existsByTitleAndOrganizationId(request.getTitle(), event.getOrganizationId())) {
                throw new RuntimeException("An event with this title already exists in your organization.");
            }
            event.setTitle(request.getTitle());
        }

        if (request.getCategoryId() != null) {
            if (!categoryRepository.existsById(request.getCategoryId())) {
                throw new RuntimeException("The selected category does not exist.");
            }
            event.setCategoryId(request.getCategoryId());
        }

        if (request.getStartDatetime() != null) event.setStartDateTime(request.getStartDatetime());
        if (request.getEndDatetime() != null) event.setEndDateTime(request.getEndDatetime());

        if (event.getEndDateTime().isBefore(event.getStartDateTime())) {
            throw new RuntimeException("Event end time cannot be before the start time.");
        }

        // 4. Update Text & Metadata Fields
        if (request.getDescription() != null && !request.getDescription().isBlank()) event.setDescription(request.getDescription());
        if(request.getLat() != null && request.getLon() != null) event.setLocation(LocationUtil.createPoint(request.getLat(),request.getLon()));
        if (request.getVenue() != null && !request.getVenue().isBlank()) event.setVenue(request.getVenue());
        if (request.getAddress() != null && !request.getAddress().isBlank()) event.setAddress(request.getAddress());
        if (request.getCity() != null&& !request.getCity().isBlank()) event.setCity(request.getCity());
        if (request.getState() != null&& !request.getState().isBlank()) event.setState(request.getState());
        if (request.getCountry() != null&& !request.getCountry().isBlank()) event.setCountry(request.getCountry());
        if (request.getLayoutType() != null&& !request.getLayoutType().isBlank()) event.setLayoutType(request.getLayoutType());
        if (request.getTags() != null&& !request.getTags().isEmpty()) event.setTags(request.getTags());
        if (request.getTypeSpecificData() != null && !request.getTypeSpecificData().isBlank()) event.setTypeSpecificData(request.getTypeSpecificData());

        // 5. Handle the Image Upload with Ghost-File Cleanup
        if (request.getImage() != null && !request.getImage().isEmpty()) {
            String oldFilePath = event.getImageUrl();
            try {
                // Assuming FileType.IMAGE exists in your enum
                String newImageUrl = fileService.saveFile(request.getImage(), FileType.IMAGE);
                event.setImageUrl(newImageUrl);

                if (oldFilePath != null && !oldFilePath.isBlank()) {
                    try {
                        fileService.deleteFile(oldFilePath);
                    } catch (Exception e) {
                        log.error("Could not delete old event image for {}. File path: {}", event.getTitle(), oldFilePath, e);
                    }
                }
            } catch (Exception e) {
                log.error("Failed to save event picture", e);
                throw new RuntimeException("Failed to upload the event image. Please try again.");
            }
        }

        event.setModifiedBy(currentUser.getId());

        eventRepository.save(event);

        // RAG ADDED: refresh chatbot knowledge if this event is already public.
        requestRagReindexIfPublished(eventId);

        log.info("Event '{}' updated successfully by User ID: {}", event.getTitle(), currentUser.getId());

    }

    // Inside LandingPageService.java

    public List<PublicEventCardDTO> getExplorePageEvents() {
        // 1. Fetch only PUBLISHED events, ordered by upcoming date
        // 1. Fetch DTOs directly from the database (fully populated including the slug)
        List<PublicEventCardDTO> publishedEvents = eventRepository.findByStatusOrderByStartDatetimeAsc(EventStatus.PUBLISHED);

        // 2. Filter out items where the slug is null or empty
        return publishedEvents.stream()
                .filter(event -> event.getSlug() != null && !event.getSlug().isBlank()) // Use event.getSlug() if DTO is a standard class, not a record
                .toList();
    }

    @Transactional
    public void publishEvent(UUID eventId) {
        User currentUser = SecurityUtil.getCurrentUser();
        // Verify ownership (Use your existing helper method here)
        verifyEventOwnership(eventId, currentUser);

        Event event = eventRepository.findById(eventId)
                .orElseThrow(() -> new RuntimeException("Event not found."));

        // 1. Check if they have at least one ticket
        if (ticketTierRepository.findByEventId(eventId).isEmpty()) {
            throw new RuntimeException("Cannot publish: You must create at least one ticket tier.");
        }

        // 2. Check if they have built a landing page
        if (landingPageRepository.findByEventId(eventId).isEmpty()) {
            throw new RuntimeException("Cannot publish: You must design a landing page first.");
        }

        // 3. Paid events need a payment method
        boolean paid = ticketTierRepository.findByEventId(eventId).stream()
                .anyMatch(tier -> tier.getPrice().signum() > 0);
        if (paid && !paymentAccountRepository.existsByOrganizationIdAndActiveTrue(event.getOrganizationId())) {
            throw new RuntimeException("PAYMENT_SETUP_REQUIRED: Add your Safepay keys before publishing.");
        }

        event.setStatus(EventStatus.PUBLISHED); // Assuming status is a String or Enum

        try {
            eventRepository.save(event);

            // RAG ADDED: first automatic indexing when an event becomes public.
            requestRagReindexIfPublished(eventId);

            log.info("Event {} is now LIVE and RAG indexing was requested.", eventId);
        } catch (RuntimeException e) {
            throw new RuntimeException("Couldn't publish the event: " + e.getMessage(), e);
        }
    }

    @Transactional
    public void unpublishEvent(UUID eventId) {
        User currentUser = SecurityUtil.getCurrentUser();
        verifyEventOwnership(eventId, currentUser);

        Event event = eventRepository.findById(eventId)
                .orElseThrow(() -> new RuntimeException("Event not found."));

        event.setStatus(EventStatus.DRAFT); // Reverts it to draft mode

        try {
            eventRepository.save(event);
            log.info("Event {} has been unpublished.", eventId);
        } catch (RuntimeException e) {
            throw new RuntimeException("Couldn't publish the event"+e);
        }
    }

    @Transactional(readOnly = true)
    public boolean isEventPublished(UUID eventId) {
        return eventRepository.findById(eventId)
                .map(e -> EventStatus.PUBLISHED.equals(e.getStatus()))
                .orElse(false);
    }

    //Tickets
    @Transactional
    public TicketTier addTicketTier(UUID eventId, CreateTicketTierRequest request) {
        User currentUser = SecurityUtil.getCurrentUser();
        if (currentUser == null) throw new RuntimeException("Unauthorized.");

        // 1. Fetch Event & Verify Ownership
        Event event = eventRepository.findById(eventId)
                .orElseThrow(() -> new RuntimeException("Event not found."));

        OrganizationMember member = organizationMemberRepository
                .findByOrganizationIdAndUserId(event.getOrganizationId(), currentUser.getId())
                .orElseThrow(() -> new RuntimeException("Access denied."));

        if (member.getRole() != OrgRole.OWNER) {
            throw new RuntimeException("Only Organization Owners can manage ticketing.");
        }

        // 2. Business Validation: No duplicate tier names
        if (ticketTierRepository.existsByEventIdAndTierNameIgnoreCase(eventId, request.getTierName())) {
            throw new RuntimeException("A ticket tier with this name already exists for this event.");
        }

        // 3. Create and Save
        TicketTier tier = new TicketTier();
        tier.setEventId(eventId);
        tier.setTierName(request.getTierName());
        tier.setPrice(request.getPrice());
        tier.setTotalCapacity(request.getTotalCapacity());
        tier.setCreatedBy(currentUser.getId());
        tier.setModifiedBy(currentUser.getId());


        TicketTier savedTier = ticketTierRepository.save(tier);

        // RAG ADDED: ticket data is part of PublicEventResponse.
        requestRagReindexIfPublished(eventId);

        log.info("Ticket Tier '{}' added to Event {} by User {}", tier.getTierName(), eventId, currentUser.getId());
        return savedTier;
    }

    public List<TicketTier> getTicketTiersByEventId(UUID eventId) {
        User currentUser = SecurityUtil.getCurrentUser();
        if (currentUser == null) throw new RuntimeException("Unauthorized.");
        verifyEventOwnership(eventId,currentUser);
        return ticketTierRepository.findByEventId(eventId);
    }

    public TicketTier getTicketTierById(UUID ticketId) {

        User currentUser = SecurityUtil.getCurrentUser();
        if (currentUser == null) throw new RuntimeException("Unauthorized.");

        TicketTier ticketTier = ticketTierRepository.findById(ticketId)
                .orElseThrow(() -> new RuntimeException("Ticket Tier not found."));

        verifyEventOwnership(ticketTier.getEventId(),currentUser);
        return ticketTier;
    }

    @Transactional
    public TicketTier updateTicketTier(UUID eventId, UUID ticketId, UpdateTicketTierRequest request) {
        User currentUser = SecurityUtil.getCurrentUser();

        if (currentUser == null) throw new RuntimeException("Unauthorized.");

        verifyEventOwnership(eventId, currentUser);

        TicketTier tier = getTicketTierById(ticketId);
        if (!tier.getEventId().equals(eventId)) {
            throw new RuntimeException("Ticket tier does not belong to this event.");
        }
        if (request.getTierName() != null && !tier.getTierName().equals(request.getTierName())) {
            if (ticketTierRepository.existsByEventIdAndTierNameIgnoreCase(eventId, request.getTierName())) {
                throw new RuntimeException("A ticket tier with this name already exists.");
            }
            tier.setTierName(request.getTierName());
        }

        if (request.getPrice() != null ) tier.setPrice(request.getPrice());

        if (request.getTotalCapacity() != null) {
            if (request.getTotalCapacity() < tier.getQuantitySold()) {
                throw new RuntimeException("Cannot lower capacity below the number of tickets already sold.");
            }
            tier.setTotalCapacity(request.getTotalCapacity());
        }

        tier.setModifiedBy(currentUser.getId());


        TicketTier savedTier = ticketTierRepository.save(tier);

        // RAG ADDED: keep ticket name/price/capacity knowledge current.
        requestRagReindexIfPublished(eventId);

        return savedTier;
    }

    @Transactional
    public void deleteTicketTier(UUID eventId, UUID ticketId) {
        User currentUser = SecurityUtil.getCurrentUser();
        if (currentUser == null) throw new RuntimeException("Unauthorized.");

        verifyEventOwnership(eventId, currentUser);

        TicketTier tier = getTicketTierById(ticketId);
        if (!tier.getEventId().equals(eventId)) {
            throw new RuntimeException("Ticket tier does not belong to this event.");
        }
        // Crucial Business Logic: Prevent deleting a tier if people paid for it
        if (tier.getQuantitySold() > 0) {
            throw new RuntimeException("Cannot delete this ticket tier because tickets have already been sold.");
        }

        ticketTierRepository.delete(tier);

        // RAG ADDED: remove deleted tier from chatbot knowledge after commit.
        requestRagReindexIfPublished(eventId);

        log.info("Ticket Tier '{}' deleted successfully.", tier.getTierName());
    }

    //SubEvents
    @Transactional
    public SubEvent addSubEvent(UUID eventId, CreateSubEventRequest request) {
        User currentUser = SecurityUtil.getCurrentUser();
        if (currentUser == null) throw new RuntimeException("Unauthorized.");

        // 1. Fetch Event & Verify Ownership
        Event event = eventRepository.findById(eventId)
                .orElseThrow(() -> new RuntimeException("Event not found."));

        OrganizationMember member = organizationMemberRepository
                .findByOrganizationIdAndUserId(event.getOrganizationId(), currentUser.getId())
                .orElseThrow(() -> new RuntimeException("Access denied."));

        if (member.getRole() != OrgRole.OWNER) {
            throw new RuntimeException("Only Organization Owners can manage the agenda.");
        }

        // 2. Validate Time Logic
        if (request.getEndTime().isBefore(request.getStartTime())) {
            throw new RuntimeException("Sub-event end time cannot be before the start time.");
        }

        // Optional: Ensure sub-event dates fall within the main event dates
        if (request.getStartTime().isBefore(event.getStartDateTime()) ||
                request.getEndTime().isAfter(event.getEndDateTime())) {
            throw new RuntimeException("Sub-event times must fall within the main event's duration.");
        }

        // 3. Create the SubEvent
        SubEvent subEvent = new SubEvent();
        subEvent.setEventId(eventId);
        subEvent.setTitle(request.getTitle());
        subEvent.setDescription(request.getDescription());
        subEvent.setStartTime(request.getStartTime());
        subEvent.setEndTime(request.getEndTime());
        subEvent.setRoomOrLocation(request.getRoomOrLocation());
        subEvent.setCapacityLimit(request.getCapacityLimit());
        if (request.getRulesConfig() != null && !request.getRulesConfig().isBlank()) subEvent.setRulesConfig(request.getRulesConfig());
        subEvent.setCreatedBy(currentUser.getId());
        subEvent.setModifiedBy(currentUser.getId());

        // 4. Handle Image Upload (Speaker Headshot / Map)
        if (request.getImage() != null && !request.getImage().isEmpty()) {
            try {
                // Adjust FileType enum based on your actual file service implementation
                String imageUrl = fileService.saveFile(request.getImage(), FileType.IMAGE);
                subEvent.setImageUrl(imageUrl);
            } catch (Exception e) {
                log.error("Failed to save sub-event image", e);
                throw new RuntimeException("Failed to upload image. Please try again.");
            }
        }

        SubEvent savedSubEvent = subEventRepository.save(subEvent);

        // RAG ADDED: agenda/sub-event data is part of PublicEventResponse.
        requestRagReindexIfPublished(eventId);

        log.info("Sub-event '{}' added to Event {} by User {}", subEvent.getTitle(), eventId, currentUser.getId());
        return savedSubEvent;
    }

    public List<SubEvent> getSubEventsByEventId(UUID eventId) {
        User currentUser = SecurityUtil.getCurrentUser();
        if (currentUser == null) throw new RuntimeException("Unauthorized.");

        verifyEventOwnership(eventId, currentUser);
        return subEventRepository.findByEventIdOrderByStartTimeAsc(eventId);
    }

    public SubEvent getSubEventById(UUID subEventId) {
        User currentUser = SecurityUtil.getCurrentUser();
        if (currentUser == null) throw new RuntimeException("Unauthorized.");
        SubEvent subEvent = subEventRepository.findById(subEventId)
                .orElseThrow(() -> new RuntimeException("Sub Event not found."));
        verifyEventOwnership(subEvent.getEventId(), currentUser);

        return subEvent;
    }

    @Transactional
    public SubEvent updateSubEvent(UUID eventId, UUID subEventId, UpdateSubEventRequest request) {
        User currentUser = SecurityUtil.getCurrentUser();
        if (currentUser == null) throw new RuntimeException("Unauthorized.");

        verifyEventOwnership(eventId, currentUser);

        SubEvent subEvent = getSubEventById(subEventId);

        if (!subEvent.getEventId().equals(eventId)) {
            throw new RuntimeException("Sub-event does not belong to this event.");
        }

        Event event = eventRepository.findById(subEvent.getEventId()).orElseThrow(() -> new RuntimeException("Event not found."));

        if (request.getStartTime().isBefore(event.getStartDateTime()) ||
                request.getEndTime().isAfter(event.getEndDateTime())) {
            throw new RuntimeException("Sub-event times must fall within the main event's duration.");
        }

        if (request.getTitle() != null && !request.getTitle().isBlank()) subEvent.setTitle(request.getTitle());
        if (request.getDescription() != null&& !request.getDescription().isBlank())  subEvent.setDescription(request.getDescription());
        if (request.getStartTime() != null) subEvent.setStartTime(request.getStartTime());
        if (request.getEndTime() != null) subEvent.setEndTime(request.getEndTime());
        if (request.getRoomOrLocation() != null&& !request.getRoomOrLocation().isBlank()) subEvent.setRoomOrLocation(request.getRoomOrLocation());
        if (request.getCapacityLimit() != null) subEvent.setCapacityLimit(request.getCapacityLimit());
        if (request.getRulesConfig() != null && !request.getRulesConfig().isBlank()) subEvent.setRulesConfig(request.getRulesConfig());

        if (subEvent.getEndTime().isBefore(subEvent.getStartTime())) {
            throw new RuntimeException("End time cannot be before start time.");
        }

        // Handle File Update & Cleanup
        if (request.getImage() != null && !request.getImage().isEmpty()) {
            String oldFilePath = subEvent.getImageUrl();
            try {
                // Adjust FileType based on your enum
                String newImageUrl = fileService.saveFile(request.getImage(), FileType.IMAGE);
                subEvent.setImageUrl(newImageUrl);

                if (oldFilePath != null && !oldFilePath.isBlank()) {
                    try {
                        fileService.deleteFile(oldFilePath);
                    } catch (Exception e) {
                        log.error("Could not delete old sub-event image: {}", oldFilePath);
                    }
                }
            } catch (Exception e) {
                throw new RuntimeException("Failed to update image.");
            }
        }

        subEvent.setModifiedBy(currentUser.getId());

        SubEvent savedSubEvent = subEventRepository.save(subEvent);

        // RAG ADDED: refresh agenda information for published events.
        requestRagReindexIfPublished(eventId);

        return savedSubEvent;
    }

    @Transactional
    public void deleteSubEvent(UUID eventId, UUID subEventId) {
        User currentUser = SecurityUtil.getCurrentUser();
        verifyEventOwnership(eventId, currentUser);

        SubEvent subEvent = getSubEventById(subEventId);

        if (!subEvent.getEventId().equals(eventId)) {
            throw new RuntimeException("Sub-event does not belong to this event.");
        }

        // Delete associated image from storage
        if (subEvent.getImageUrl() != null && !subEvent.getImageUrl().isBlank()) {
            try {
                fileService.deleteFile(subEvent.getImageUrl());
            } catch (Exception e) {
                log.error("Failed to delete sub-event image during deletion: {}", subEvent.getImageUrl());
            }
        }

        subEventRepository.delete(subEvent);

        // RAG ADDED: remove deleted agenda item from chatbot knowledge.
        requestRagReindexIfPublished(eventId);
    }

    //LandingPage
    @Transactional
    public LandingPage configureLandingPage(UUID eventId, ConfigureLandingPageRequest request) {
        User currentUser = SecurityUtil.getCurrentUser();
        verifyEventOwnership(eventId, currentUser);

        // Fetch the existing page or create a new one
        LandingPage landingPage = landingPageRepository.findByEventId(eventId)
                .orElseGet(() -> {
                    LandingPage newPage = new LandingPage();
                    newPage.setEventId(eventId);
                    newPage.setCreatedBy(currentUser.getId());
                    newPage.setModifiedBy(currentUser.getId());

                    return newPage;
                });
        landingPage.setModifiedBy(currentUser.getId());

        if (request.getSlug() != null && !request.getSlug().isBlank()) {

            // THE NEW CHECK: Manually enforce the Regex pattern in the Service layer
            if (!request.getSlug().matches("^[a-z0-9-]+$")) {
                throw new RuntimeException("Invalid slug format. Use only lowercase letters, numbers, and hyphens (no spaces allowed).");
            }

            // Only check the database if they are actually changing it to a NEW slug
            if (!request.getSlug().equals(landingPage.getSlug())) {
                Optional<LandingPage> existingSlugOwner = landingPageRepository.findBySlug(request.getSlug());
                if (existingSlugOwner.isPresent() && !existingSlugOwner.get().getEventId().equals(eventId)) {
                    throw new RuntimeException("This custom URL is already taken by another event.");
                }
            }
            landingPage.setSlug(request.getSlug());
        }

        // --- 2. Safely Update the Theme JSON ---
        if (request.getThemeConfigJson() != null && !request.getThemeConfigJson().isBlank()) {
            // Only validate the JSON if they actually sent a new JSON payload
            validateThemeConfig(request.getThemeConfigJson());
            landingPage.setThemeConfigJson(request.getThemeConfigJson());
        }

        // --- 3. Final Safety Net for Brand New Pages ---
        if (landingPage.getSlug() == null || landingPage.getThemeConfigJson() == null) {
            throw new RuntimeException("Cannot create a new landing page without both a URL slug and a theme config.");
        }

        LandingPage savedLandingPage = landingPageRepository.save(landingPage);

        // RAG ADDED: landing-page slug/design is part of indexed public event data.
        requestRagReindexIfPublished(eventId);

        log.info("Landing Page configured for Event ID: {}", eventId);
        return savedLandingPage;
    }


    // Used by the Organizer to see their settings in the dashboard
    public LandingPage getLandingPageByEventId(UUID eventId) {
        verifyEventOwnership(eventId, Objects.requireNonNull(SecurityUtil.getCurrentUser()));

        // Return the page if it exists, otherwise safely return null
        return landingPageRepository.findByEventId(eventId).orElse(null);
    }

    // Used by the Public Web (Arsam's frontend) when someone visits the URL
    public LandingPage getLandingPageBySlug(String customSlug) {
        return landingPageRepository.findBySlug(customSlug)
                .orElseThrow(() -> new RuntimeException("Page not found."));
    }

    public PublicEventResponse getPublicEventDetails(String slug) {
        // 1. Find the landing page by its slug
        LandingPage landingPage = landingPageRepository.findBySlug(slug)
                .orElseThrow(() -> new RuntimeException("The requested event page could not be found."));

        // 2. Fetch the associated event details
        Event event = eventRepository.findById(landingPage.getEventId())
                .orElseThrow(() -> new RuntimeException("Associated event data is missing."));

        // 3. THE BOUNCER CHECK: Enforce lifecycle validation
        if (!EventStatus.PUBLISHED.equals(event.getStatus())) {
            throw new RuntimeException("This event page is currently a private draft and is not active.");
        }

        // 4. Gather the related active data items
        List<TicketTier> ticketTiers = ticketTierRepository.findByEventId(event.getId());
        List<SubEvent> subEvents = subEventRepository.findByEventIdOrderByStartTimeAsc(event.getId());
        List<Sponsor> sponsors = sponsorRepository.findByEventId(event.getId());

        // 5. Map everything into our Master DTO structure
        PublicEventResponse.EventCoreDetails details = PublicEventResponse.EventCoreDetails.builder()
                .id(event.getId())
                .title(event.getTitle())
                .description(event.getDescription())
                .imageUrl(event.getImageUrl())
                .startDatetime(event.getStartDateTime())
                .endDatetime(event.getEndDateTime())
                .venueName(event.getVenue())
                .formattedAddress(event.getAddress())
                .searchTags(event.getTags())
                .build();

        PublicEventResponse.LandingPageDesign design = PublicEventResponse.LandingPageDesign.builder()
                .customSlug(landingPage.getSlug())
                .themeConfigJson(landingPage.getThemeConfigJson())
                .build();

        List<PublicEventResponse.TicketTierDetails> publicTickets = ticketTiers.stream()
                .map(t -> PublicEventResponse.TicketTierDetails.builder()
                        .id(t.getId())
                        .tierName(t.getTierName())
                        .price(t.getPrice())
                        .isSoldOut(t.getQuantitySold() >= t.getTotalCapacity()) // Dynamic business calculation
                        .build())
                .toList();

        List<PublicEventResponse.SubEventDetails> publicAgenda = subEvents.stream()
                .map(s -> PublicEventResponse.SubEventDetails.builder()
                        .id(s.getId())
                        .title(s.getTitle())
                        .description(s.getDescription())
                        .startTime(s.getStartTime())
                        .endTime(s.getEndTime())
                        .roomOrLocation(s.getRoomOrLocation())
                        .imageUrl(s.getImageUrl())
                        .build())
                .toList();

        List<PublicEventResponse.SponsorDetails> sponsor = sponsors.stream()
                .map(s -> PublicEventResponse.SponsorDetails.builder()
                        .name(s.getName())
                        .sponsorTier(s.getSponsorTier())
                        .logoUrl(s.getLogoUrl())
                        .websiteUrl(s.getWebsiteUrl())
                        .build())
                .toList();

        return PublicEventResponse.builder()
                .eventDetails(details)
                .landingPageDesign(design)
                .tickets(publicTickets)
                .agenda(publicAgenda)
                .sponsors(sponsor)
                .build();
    }

    public Sponsor addSponsor(UUID eventId, SponsorRequest request) {
        User currentUser = SecurityUtil.getCurrentUser();
        if (currentUser == null) throw new RuntimeException("Unauthorized.");
        verifyEventOwnership(eventId, currentUser);

        Sponsor sponsor = new Sponsor();
        sponsor.setEventId(eventId);
        sponsor.setName(request.getName());
        sponsor.setSponsorTier(request.getSponsorTier());
        if (request.getLogo() != null && !request.getLogo().isEmpty()) {
            try {
                // Adjust FileType enum based on your actual file service implementation
                String imageUrl = fileService.saveFile(request.getLogo(), FileType.IMAGE);
                sponsor.setLogoUrl(imageUrl);
            } catch (Exception e) {
                log.error("Failed to save sub-event image", e);
                throw new RuntimeException("Failed to upload image. Please try again.");
            }
        }
        if (request.getWebsiteUrl() != null && !request.getWebsiteUrl().isBlank()) {

            sponsor.setWebsiteUrl(request.getWebsiteUrl());
        }
        sponsor.setCreatedAt(LocalDateTime.now());
        sponsor.setCreatedBy(currentUser.getId());
        sponsor.setModifiedAt(LocalDateTime.now());
        sponsor.setModifiedBy(currentUser.getId());

        Sponsor savedSponsor = sponsorRepository.save(sponsor);

        // RAG ADDED: sponsor data is part of PublicEventResponse.
        requestRagReindexIfPublished(eventId);

        return savedSponsor;
    }

    // 2. READ (Fetch all for an event)
    public List<Sponsor> getEventSponsors(UUID eventId) {
        User currentUser = SecurityUtil.getCurrentUser();
        if (currentUser == null) throw new RuntimeException("Unauthorized.");
        verifyEventOwnership(eventId, currentUser);
        // You can use the custom OrderBy method here if you added it to the repo
        return sponsorRepository.findByEventId(eventId);
    }

    // 3. DELETE
    public void deleteSponsor(UUID eventId, UUID sponsorId) {
        User currentUser = SecurityUtil.getCurrentUser();
        if (currentUser == null) throw new RuntimeException("Unauthorized.");
        verifyEventOwnership(eventId, currentUser);
        Sponsor sponsor = sponsorRepository.findByIdAndEventId(sponsorId, eventId)
                .orElseThrow(() -> new RuntimeException("Sponsor not found"));
        sponsorRepository.delete(sponsor);

        // RAG ADDED: remove deleted sponsor from chatbot knowledge.
        requestRagReindexIfPublished(eventId);
    }

    public DiscountCode createDiscountCode(UUID eventId, DiscountCodeRequest request) {
        User currentUser = SecurityUtil.getCurrentUser();
        if (currentUser == null) throw new RuntimeException("Unauthorized.");
        verifyEventOwnership(eventId, currentUser);

        // Prevent duplicate codes for the same event
        if (discountCodeRepository.existsByCodeAndEventId(request.getCode().toUpperCase(), eventId)) {
            throw new RuntimeException("A discount code with this name already exists for this event.");
        }
        Event event = eventRepository.findById(eventId)
                .orElseThrow(() -> new RuntimeException("Event Not Found"));

        if(request.getValidUntil().isAfter(event.getEndDateTime())) throw new RuntimeException("Discount Validity Cannot be after Event end date");

        DiscountCode discount = new DiscountCode();
        discount.setEventId(eventId);
        discount.setCode(request.getCode().toUpperCase()); // Normalize to uppercase
        discount.setDiscountValue(request.getDiscountValue());
        discount.setMaxUses(request.getMaxUses());
        discount.setTimesUsed(0); // Always starts at 0
        discount.setValidUntil(request.getValidUntil());
        discount.setStatus(AppStatus.ACTIVE);
        discount.setCreatedAt(LocalDateTime.now());
        discount.setCreatedBy(currentUser.getId());
        discount.setModifiedAt(LocalDateTime.now());
        discount.setModifiedBy(currentUser.getId());

        return discountCodeRepository.save(discount);
    }

    // 2. READ
    public List<DiscountCode> getEventDiscountCodes(UUID eventId) {
        User currentUser = SecurityUtil.getCurrentUser();
        if (currentUser == null) throw new RuntimeException("Unauthorized.");
        verifyEventOwnership(eventId, currentUser);
        return discountCodeRepository.findByEventId(eventId);
    }

    // 3. UPDATE (Edit all details)
    public DiscountCode updateDiscountCode(UUID eventId, UUID codeId, DiscountCodeRequest request) {
        User currentUser = SecurityUtil.getCurrentUser();
        if (currentUser == null) throw new RuntimeException("Unauthorized.");
        verifyEventOwnership(eventId, currentUser);

        DiscountCode discount = discountCodeRepository.findByIdAndEventId(codeId, eventId)
                .orElseThrow(() -> new RuntimeException("Discount Code not found"));
        Event event = eventRepository.findById(eventId)
                .orElseThrow(() -> new RuntimeException("Event Not Found"));

        if(request.getMaxUses() < discount.getTimesUsed()) throw new RuntimeException("Cannot decrease the usage limit below times used");
        if(request.getValidUntil().isAfter(event.getEndDateTime())) throw new RuntimeException("Discount Validity Cannot be after event end date");

        // Update the fields
        discount.setCode(request.getCode().toUpperCase());
        discount.setDiscountValue(request.getDiscountValue());
        discount.setMaxUses(request.getMaxUses());
        discount.setValidUntil(request.getValidUntil());
        discount.setModifiedAt(LocalDateTime.now());
        discount.setModifiedBy(currentUser.getId());

        return discountCodeRepository.save(discount);
    }

    // 4. QUICK TOGGLE STATUS (Turn ON/OFF quickly without editing everything)
    public DiscountCode toggleStatus(UUID eventId, UUID codeId) {
        User currentUser = SecurityUtil.getCurrentUser();
        if (currentUser == null) throw new RuntimeException("Unauthorized.");
        verifyEventOwnership(eventId, currentUser);

        // 1. Fetch the discount or throw an error if missing
        DiscountCode discount = discountCodeRepository.findByIdAndEventId(codeId, eventId)
                .orElseThrow(() -> new RuntimeException("Discount Code not found: " + codeId));

        // 2. Safely read current status and toggle it
        AppStatus currentStatus = discount.getStatus();

        // If it is currently ACTIVE, make it INACTIVE. Otherwise, make it ACTIVE.
        AppStatus newStatus = AppStatus.ACTIVE.equals(currentStatus) ? AppStatus.INACTIVE : AppStatus.ACTIVE;

        // 3. Save and return
        discount.setStatus(newStatus);
        return discountCodeRepository.save(discount);
    }

    // 5. DELETE
    public void deleteDiscountCode(UUID eventId, UUID codeId) {
        User currentUser = SecurityUtil.getCurrentUser();
        if (currentUser == null) throw new RuntimeException("Unauthorized.");
        verifyEventOwnership(eventId, currentUser);

        DiscountCode discount = discountCodeRepository.findByIdAndEventId(codeId, eventId)
                .orElseThrow(() -> new RuntimeException("Discount Code not found"));
        discountCodeRepository.delete(discount);
    }
    public BigDecimal validatePromoCodeForPublic(UUID eventId, String code) {
        DiscountCode discount = discountCodeRepository.findByCodeAndEventId(code.toUpperCase(), eventId)
                .orElseThrow(() -> new RuntimeException("Invalid Promo Code."));

        if (!discount.getStatus().equals(AppStatus.ACTIVE)) {
            throw new RuntimeException("This promo code is no longer active.");
        }

        if (discount.getTimesUsed() >= discount.getMaxUses()) {
            throw new RuntimeException("This promo code has reached its usage limit.");
        }

        LocalDateTime now = LocalDateTime.now();
        if (discount.getValidUntil() != null && now.isAfter(discount.getValidUntil())) {
            throw new RuntimeException("This promo code has expired.");
        }

        // If it passes all checks, return the percentage (e.g., 15.0)
        return discount.getDiscountValue();
    }

    @Transactional
    public int sendCustomBroadcastEmail(UUID eventId, BroadcastEmailRequest request){
        verifyEventOwnership(eventId, Objects.requireNonNull(SecurityUtil.getCurrentUser()));

        // 1. Fetch all unique emails for this event
        List<String> attendeeEmails = attendeeTicketRepository.findDistinctEmailsByEventId(eventId);

        if (attendeeEmails.isEmpty()) {
            throw new RuntimeException("No attendees found for this event. Email not sent.");
        }

        // 2. Send the custom email using the BCC helper we built in Step 3
        try {
            emailService.sendBccEmail(attendeeEmails, request.getSubject(), request.getMessageBody());
            EmailBroadcastHistory history = new EmailBroadcastHistory();
            history.setEventId(eventId);
            history.setSubject(request.getSubject());
            history.setMessageBody(request.getMessageBody());
            history.setRecipientCount(attendeeEmails.size());
            history.setSentAt(LocalDateTime.now());
            emailBroadcastHistoryRepository.save(history);
        }catch (Exception e){
            log.error("Error Sending email: "+ e.getMessage());
            throw new RuntimeException("Error Sending email: Email not sent. "+ e.getMessage());
        }
        return attendeeEmails.size();
    }

    @Transactional
    public int sendCustomEmail(UUID eventId, CustomEmailRequest request){
        verifyEventOwnership(eventId, Objects.requireNonNull(SecurityUtil.getCurrentUser()));

        // 1. Fetch all unique emails for this event
        List<String> attendeeEmails = request.getEmail();

        if (attendeeEmails.isEmpty()) {
            throw new RuntimeException("emails are empty. Email not sent.");
        }

        // 2. Send the custom email using the BCC helper we built in Step 3
        try {
            emailService.sendBccEmail(attendeeEmails, request.getSubject(), request.getMessageBody());
            EmailBroadcastHistory history = new EmailBroadcastHistory();
            history.setEventId(eventId);
            history.setSubject(request.getSubject());
            history.setMessageBody(request.getMessageBody());
            history.setRecipientCount(attendeeEmails.size());
            history.setSentAt(LocalDateTime.now());
            emailBroadcastHistoryRepository.save(history);
        }catch (Exception e){
            log.error("Error Sending email: "+ e.getMessage());
            throw new RuntimeException("Error Sending email: Email not sent. "+ e.getMessage());
        }
        return attendeeEmails.size();
    }

    public List<MyEventsResponse> getMyEvents() {
        User user = userRepository.findByUsername(Objects.requireNonNull(SecurityUtil.getCurrentUser()).getUsername())
                .orElseThrow(() -> new RuntimeException("User Not Found"));

        List<Order> orders = orderRepository.findByBuyerId(user.getId());
        if (orders.isEmpty()) return List.of();

        // 1. Extract unique Event IDs and fetch Events
        Set<UUID> eventIds = orders.stream().map(Order::getEventId).collect(Collectors.toSet());
        Map<UUID, Event> eventMap = eventRepository.findAllById(eventIds).stream()
                .collect(Collectors.toMap(Event::getId, event -> event));

        // 2. Fetch associated Landing Pages in bulk (Safely handling any dirty data)
        Map<UUID, LandingPage> landingPageMap = landingPageRepository.findByEventIdIn(eventIds).stream()
                .collect(Collectors.toMap(
                        LandingPage::getEventId,
                        lp -> lp,
                        (existing, replacement) -> existing // If a duplicate exists, keep the first one and ignore the crash
                ));

        // 3. Extract unique Org IDs and Category IDs from the fetched Events
        Set<UUID> orgIds = eventMap.values().stream()
                .map(Event::getOrganizationId).filter(Objects::nonNull).collect(Collectors.toSet());
        Set<UUID> catIds = eventMap.values().stream()
                .map(Event::getCategoryId).filter(Objects::nonNull).collect(Collectors.toSet());

        // 4. Bulk fetch Organizations and Categories
        Map<UUID, Organization> orgMap = organizationRepository.findAllById(orgIds).stream()
                .collect(Collectors.toMap(Organization::getId, org -> org));
        Map<UUID, Category> catMap = categoryRepository.findAllById(catIds).stream()
                .collect(Collectors.toMap(Category::getId, cat -> cat));

        List<MyEventsResponse> responseList = new ArrayList<>();
        Set<String> seenSlugs = new HashSet<>();

        // 5. Map to DTO in memory
        for (Order order : orders) {
            Event event = eventMap.get(order.getEventId());
            if (event == null) continue;

            LandingPage landingPage = landingPageMap.get(event.getId());
            if (landingPage == null) continue;

            String slug = landingPage.getSlug();

            // Deduplication
            if (seenSlugs.contains(slug)) continue;
            seenSlugs.add(slug);

            Organization org = orgMap.get(event.getOrganizationId());
            Category cat = catMap.get(event.getCategoryId());

            responseList.add(MyEventsResponse.builder()
                    .title(event.getTitle())
                    .organization(org != null ? org.getName() : "Unknown")
                    .category(cat != null ? cat.getName() : "Unknown")
                    .image(event.getImageUrl())
                    .slug(slug)
                    .start(event.getStartDateTime())
                    .venue(event.getVenue())
                    .city(event.getCity())
                    .state(event.getState())
                    .address(event.getAddress())
                    .country(event.getCountry())
                    .build());
        }

        return responseList.stream()
                .sorted(Comparator.comparing(MyEventsResponse::getStart).reversed())
                .toList();
    }


    @Scheduled(cron = "0 */15 * * * *")
    @Transactional // Transactional so we can save the boolean updates safely
    public void processGcrStyleReminders() {
        log.info("Checking for upcoming event reminders...");
        LocalDateTime now = LocalDateTime.now();

        // ==========================================
        // 1. CHECK FOR 24-HOUR REMINDERS
        // ==========================================
        LocalDateTime in24Hours = now.plusHours(24);
        List<Event> events24h = eventRepository.findEventsNeeds24HourReminder(now, in24Hours);

        for (Event event : events24h) {
            List<String> attendeeEmails = attendeeTicketRepository.findDistinctEmailsByEventId(event.getId());
            if (!attendeeEmails.isEmpty()) {
                emailService.sendBccEmail(attendeeEmails,
                        "EventSphere: " + event.getTitle() + " starts in 24 hours!",
                        "Hi there,\n\nGet ready! " + event.getTitle() + " is exactly 24 hours away.\nVenue: " + event.getVenue());
            }
            // Skip if the 2h reminder is about to fire, to avoid two pushes at once.
            if (event.getStartDateTime().isAfter(now.plusHours(2))) {
                publishReminder(event, 24);
            }
            // UPDATE DB: Mark as sent so we never spam them again!
            event.set24HourReminderSent(true);
            eventRepository.save(event);
            log.info("Sent 24h reminder for event {}", event.getTitle());
        }

        // ==========================================
        // 2. CHECK FOR 2-HOUR REMINDERS
        // ==========================================
        LocalDateTime in2Hours = now.plusHours(2);
        List<Event> events2h = eventRepository.findEventsNeeds2HourReminder(now, in2Hours);

        for (Event event : events2h) {
            List<String> attendeeEmails = attendeeTicketRepository.findDistinctEmailsByEventId(event.getId());
            if (!attendeeEmails.isEmpty()) {
                emailService.sendBccEmail(attendeeEmails,
                        "URGENT: " + event.getTitle() + " starts in 2 hours!",
                        "Hi there,\n\nIt's almost time! " + event.getTitle() + " begins in less than 2 hours.\nHave your QR codes ready at the gate!");
            }
            publishReminder(event, 2);
            // UPDATE DB: Mark as sent!
            event.set2HourReminderSent(true);
            eventRepository.save(event);
            log.info("Sent 2h reminder for event {}", event.getTitle());
        }
    }

    @Scheduled(cron = "0 0 8 * * *")
    public void sendUpcomingEventReminders() {
        log.info("Waking up Auto-Reminder Engine at 8:00 AM...");

        // 1. Find the time window for "Tomorrow"
        LocalDateTime startOfTomorrow = LocalDateTime.now().plusDays(1).truncatedTo(ChronoUnit.DAYS);
        LocalDateTime endOfTomorrow = startOfTomorrow.plusDays(1).minusSeconds(1);

        // 2. Find all events happening tomorrow
        // (You will need to add findByStartTimeBetween in your EventRepository)
        List<Event> eventsTomorrow = eventRepository.findByStartDateTimeBetween(startOfTomorrow, endOfTomorrow);

        for (Event event : eventsTomorrow) {
            log.info("Processing reminders for event: {}", event.getTitle());

            // 3. Get all unique attendee emails
            List<String> attendeeEmails = attendeeTicketRepository.findDistinctEmailsByEventId(event.getId());

            if (attendeeEmails.isEmpty()) continue;

            // 4. Send the BCC Broadcast!
            emailService.sendBccEmail(
                    attendeeEmails,
                    "Reminder: " + event.getTitle() + " is tomorrow!",
                    "Hi there,\n\nJust a quick reminder that " + event.getTitle() +
                            " is happening tomorrow!\n\nVenue: " + event.getVenue() +
                            "\nStart Time: " + event.getStartDateTime() +
                            "\n\nPlease have your QR code tickets ready on your phone.\n\nSee you there!"
            );
        }
    }

    public List<EmailBroadcastHistory> getBroadcastHistory(UUID eventId) {
        verifyEventOwnership(eventId, Objects.requireNonNull(SecurityUtil.getCurrentUser()));
        return emailBroadcastHistoryRepository.findByEventIdOrderBySentAtDesc(eventId);
    }
    private void publishReminder(Event event, int hours) {
        if (event.getStatus() == EventStatus.CANCELLED) {
            return;
        }
        eventPublisher.publishEvent(new EventReminderEvent(
                event.getId(), event.getTitle(), event.getStartDateTime(), hours));
    }
}
