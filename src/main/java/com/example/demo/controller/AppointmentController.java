package com.example.demo.controller;

import com.example.demo.dto.BookingRequestDto;
import com.example.demo.entity.Appointment;
import com.example.demo.entity.Customer;
import com.example.demo.entity.ServiceEntity;
import com.example.demo.entity.StaffDayOff;
import com.example.demo.entity.TenantConfig;
import com.example.demo.entity.UserEntity;
import com.example.demo.repository.AppointmentRepository;
import com.example.demo.repository.CustomerRepository;
import com.example.demo.repository.ServiceRepository;
import com.example.demo.repository.StaffDayOffRepository;
import com.example.demo.repository.UserRepository;
import com.example.demo.service.TenantContextResolver;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.dao.DataIntegrityViolationException;

import java.math.BigDecimal;
import com.example.demo.service.AppointmentAuditService;
import com.example.demo.service.NotificationService;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@RestController
@RequestMapping({"/api/appointments", "/api/bookings"})
@CrossOrigin(origins = "*")
public class AppointmentController {

    private final AppointmentRepository appointmentRepository;
    private final CustomerRepository customerRepository;
    private final ServiceRepository serviceRepository;
    private final UserRepository userRepository;
    private final TenantContextResolver tenantContextResolver;
    private final AppointmentAuditService auditService;
    private final NotificationService notificationService;
    private final com.example.demo.repository.AppointmentTransactionRepository transactionRepository;
    private com.example.demo.service.AppointmentReminderService reminderService;
    private StaffDayOffRepository staffDayOffRepository;
    private com.example.demo.repository.TenantConfigRepository tenantConfigRepository;

    @Autowired(required = false)
    public void setTenantConfigRepository(com.example.demo.repository.TenantConfigRepository tenantConfigRepository) {
        this.tenantConfigRepository = tenantConfigRepository;
    }

    @Autowired(required = false)
    public void setReminderService(com.example.demo.service.AppointmentReminderService reminderService) {
        this.reminderService = reminderService;
    }

    @Autowired(required = false)
    public void setStaffDayOffRepository(StaffDayOffRepository staffDayOffRepository) {
        this.staffDayOffRepository = staffDayOffRepository;
    }

    private static final java.util.regex.Pattern STRICT_EMAIL_PATTERN =
            java.util.regex.Pattern.compile("^[a-zA-Z0-9_+&*-]+(?:\\.[a-zA-Z0-9_+&*-]+)*@(?:[a-zA-Z0-9-]+\\.)+[a-zA-Z]{2,}$");

    private boolean isValidEmail(String email) {
        return email != null && STRICT_EMAIL_PATTERN.matcher(email.trim()).matches();
    }

    @Autowired
    public AppointmentController(
            AppointmentRepository appointmentRepository,
            CustomerRepository customerRepository,
            ServiceRepository serviceRepository,
            UserRepository userRepository,
            TenantContextResolver tenantContextResolver,
            @Autowired(required = false) AppointmentAuditService auditService,
            @Autowired(required = false) NotificationService notificationService,
            @Autowired(required = false) com.example.demo.repository.AppointmentTransactionRepository transactionRepository
    ) {
        this.appointmentRepository = appointmentRepository;
        this.customerRepository = customerRepository;
        this.serviceRepository = serviceRepository;
        this.userRepository = userRepository;
        this.tenantContextResolver = tenantContextResolver;
        this.auditService = auditService;
        this.notificationService = notificationService;
        this.transactionRepository = transactionRepository;
    }

    public AppointmentController(
            AppointmentRepository appointmentRepository,
            CustomerRepository customerRepository,
            ServiceRepository serviceRepository,
            UserRepository userRepository,
            TenantContextResolver tenantContextResolver,
            @Autowired(required = false) AppointmentAuditService auditService,
            @Autowired(required = false) NotificationService notificationService
    ) {
        this(appointmentRepository, customerRepository, serviceRepository, userRepository, tenantContextResolver, auditService, notificationService, null);
    }

    public AppointmentController(
            AppointmentRepository appointmentRepository,
            CustomerRepository customerRepository,
            ServiceRepository serviceRepository,
            UserRepository userRepository,
            TenantContextResolver tenantContextResolver
    ) {
        this(appointmentRepository, customerRepository, serviceRepository, userRepository, tenantContextResolver, null, null, null);
    }

    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN', 'ADMIN', 'ROLE_STAFF', 'STAFF', 'ROLE_NAIL_TECH')")
    @GetMapping
    public List<Appointment> getAllAppointments(HttpServletRequest request) {
        String tenantId = tenantContextResolver.resolveTenantId(request);
        try {
            autoMarkNoShowAppointments(tenantId);
        } catch (Exception e) {
            // Log but don't prevent appointments fetch
        }
        List<Appointment> list = appointmentRepository.findAllByTenantId(tenantId);
        for (Appointment apt : list) {
            if ((apt.getMedicalFlags() == null || apt.getMedicalFlags().isBlank() || apt.getColorFormula() == null || apt.getColorFormula().isBlank())
                    && apt.getCustomerEmail() != null && !apt.getCustomerEmail().isBlank()) {
                customerRepository.findByTenantIdAndEmail(tenantId, apt.getCustomerEmail().trim()).ifPresent(c -> {
                    if ((apt.getMedicalFlags() == null || apt.getMedicalFlags().isBlank()) && c.getMedicalFlags() != null && !c.getMedicalFlags().isBlank()) {
                        apt.setMedicalFlags(c.getMedicalFlags());
                    }
                    if ((apt.getColorFormula() == null || apt.getColorFormula().isBlank()) && c.getColorFormula() != null && !c.getColorFormula().isBlank()) {
                        apt.setColorFormula(c.getColorFormula());
                    }
                });
            }
        }
        populatePreviousStaffHints(list);
        return list;
    }

    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN', 'ADMIN', 'ROLE_STAFF', 'STAFF', 'ROLE_NAIL_TECH')")
    @GetMapping("/anyone-queue")
    public List<Map<String, Object>> getAnyoneAvailableQueue(HttpServletRequest request) {
        String tenantId = tenantContextResolver.resolveTenantId(request);
        List<Appointment> list = appointmentRepository.findAllByTenantId(tenantId);
        populatePreviousStaffHints(list);

        List<Map<String, Object>> queue = new ArrayList<>();
        list.stream()
                .filter(apt -> apt.getStatus() != Appointment.AppointmentStatus.CANCELLED
                        && apt.getStatus() != Appointment.AppointmentStatus.COMPLETED
                        && apt.getStatus() != Appointment.AppointmentStatus.NO_SHOW)
                .filter(apt -> apt.getNailTech() == null
                        || (apt.getNotes() != null && apt.getNotes().contains("[ANYONE AVAILABLE]")))
                .sorted(java.util.Comparator.comparing(Appointment::getAppointmentTime,
                        java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())))
                .forEach(apt -> {
                    Map<String, Object> dto = new LinkedHashMap<>();
                    dto.put("id", apt.getId());
                    dto.put("customerName", apt.getCustomerName());
                    dto.put("customerPhone", apt.getCustomerPhone());
                    dto.put("customerEmail", apt.getCustomerEmail());
                    dto.put("appointmentTime", apt.getAppointmentTime() != null ? apt.getAppointmentTime().toString() : null);
                    dto.put("serviceId", apt.getService() != null ? apt.getService().getId() : null);
                    dto.put("serviceName", apt.getService() != null ? apt.getService().getName() : null);
                    dto.put("durationMinutes", apt.getService() != null ? apt.getService().getDurationMinutes() : 45);
                    dto.put("notes", apt.getNotes());
                    dto.put("staffId", apt.getNailTech() != null ? apt.getNailTech().getId() : null);
                    dto.put("unassigned", apt.getNailTech() == null);
                    dto.put("previousStaffId", apt.getPreviousStaffId());
                    dto.put("previousStaffName", apt.getPreviousStaffName());
                    queue.add(dto);
                });
        return queue;
    }

    private void populatePreviousStaffHints(List<Appointment> allAppts) {
        if (allAppts == null || allAppts.isEmpty()) return;

        Map<String, UserEntity> latestTechByEmail = new HashMap<>();
        Map<String, UserEntity> latestTechByPhone = new HashMap<>();

        allAppts.stream()
                .filter(a -> a != null && a.getStatus() == Appointment.AppointmentStatus.COMPLETED)
                .filter(a -> a.getNailTech() != null && a.getNailTech().getId() != null)
                .sorted((a, b) -> {
                    LocalDateTime ta = a.getAppointmentTime();
                    LocalDateTime tb = b.getAppointmentTime();
                    if (ta == null && tb == null) return 0;
                    if (ta == null) return 1;
                    if (tb == null) return -1;
                    return tb.compareTo(ta);
                })
                .forEach(a -> {
                    String emailKey = normalizeCustomerEmailKey(a.getCustomerEmail());
                    if (emailKey != null) {
                        latestTechByEmail.putIfAbsent(emailKey, a.getNailTech());
                    }
                    String phoneKey = normalizeCustomerPhoneKey(a.getCustomerPhone());
                    if (phoneKey != null) {
                        latestTechByPhone.putIfAbsent(phoneKey, a.getNailTech());
                    }
                });

        for (Appointment apt : allAppts) {
            if (apt == null) continue;
            boolean isUnassignedOrAnyone = apt.getNailTech() == null
                    || (apt.getNotes() != null && apt.getNotes().contains("[ANYONE AVAILABLE]"));
            if (!isUnassignedOrAnyone) continue;

            UserEntity prevTech = null;
            String emailKey = normalizeCustomerEmailKey(apt.getCustomerEmail());
            if (emailKey != null) {
                prevTech = latestTechByEmail.get(emailKey);
            }
            if (prevTech == null) {
                String phoneKey = normalizeCustomerPhoneKey(apt.getCustomerPhone());
                if (phoneKey != null) {
                    prevTech = latestTechByPhone.get(phoneKey);
                }
            }
            if (prevTech != null) {
                apt.setPreviousStaffId(prevTech.getId());
                String prevName = (prevTech.getName() != null && !prevTech.getName().isBlank())
                        ? prevTech.getName()
                        : prevTech.getUsername();
                apt.setPreviousStaffName(prevName);
            }
        }
    }

    private String normalizeCustomerEmailKey(String email) {
        if (email == null) return null;
        String norm = email.trim().toLowerCase();
        if (norm.isEmpty() || "walkin@salon.com".equals(norm)) return null;
        return norm;
    }

    private String normalizeCustomerPhoneKey(String phone) {
        if (phone == null) return null;
        String digits = phone.replaceAll("\\D", "");
        if (digits.length() < 7 || "5550000000".equals(digits)) return null;
        return digits.length() > 10 ? digits.substring(digits.length() - 10) : digits;
    }

    /**
     * Automatically scans for any PENDING appointments past their scheduled time by 15+ minutes
     * and marks them as NO_SHOW, logging into customer history.
     */
    @Transactional
    public List<Appointment> autoMarkNoShowAppointments(String tenantId) {
        LocalDateTime cutoff = LocalDateTime.now().minusMinutes(15);
        List<Appointment> candidateList = (tenantId != null && !tenantId.isBlank() && !"all".equalsIgnoreCase(tenantId))
                ? appointmentRepository.findAllByTenantId(tenantId)
                : appointmentRepository.findAll();

        List<Appointment> autoMarked = new ArrayList<>();
        for (Appointment apt : candidateList) {
            if (apt.getAppointmentTime() != null &&
                apt.getAppointmentTime().isBefore(cutoff) &&
                apt.getStatus() == Appointment.AppointmentStatus.PENDING) {

                apt.setStatus(Appointment.AppointmentStatus.NO_SHOW);
                Appointment saved = appointmentRepository.save(apt);
                autoMarked.add(saved);

                if (auditService != null) {
                    Customer customer = null;
                    if (apt.getCustomerEmail() != null && !apt.getCustomerEmail().isBlank()) {
                        customer = customerRepository.findByTenantIdAndEmail(apt.getTenantId(), apt.getCustomerEmail().trim()).orElse(null);
                    }
                    String serviceName = (apt.getService() != null && apt.getService().getName() != null)
                            ? apt.getService().getName() : "Nail Service";
                    String staffName = (apt.getNailTech() != null)
                            ? (apt.getNailTech().getName() != null ? apt.getNailTech().getName() : apt.getNailTech().getUsername())
                            : "Anyone Available";

                    auditService.logActivity(
                            apt.getTenantId(),
                            customer != null ? customer.getId() : null,
                            saved.getId(),
                            saved.getCustomerName(),
                            saved.getCustomerEmail(),
                            saved.getCustomerPhone(),
                            "NO_SHOW",
                            "SYSTEM: AUTO_NO_SHOW",
                            "Automatically marked NO_SHOW: 15+ minutes passed since " + apt.getAppointmentTime() +
                                    " for " + serviceName + " with " + staffName
                    );
                }
            }
        }
        return autoMarked;
    }

    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN', 'ADMIN', 'ROLE_STAFF', 'STAFF', 'ROLE_NAIL_TECH')")
    @PostMapping("/auto-no-show")
    public ResponseEntity<?> runAutoNoShowScan(HttpServletRequest request) {
        String tenantId = tenantContextResolver.resolveTenantId(request);
        List<Appointment> updated = autoMarkNoShowAppointments(tenantId);
        return ResponseEntity.ok(Map.of(
                "message", "Auto-scan for 15+ minute overdue appointments completed.",
                "markedCount", updated.size(),
                "appointments", updated
        ));
    }

    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN', 'ADMIN', 'ROLE_STAFF', 'STAFF', 'ROLE_NAIL_TECH')")
    @GetMapping("/customer-history")
    public ResponseEntity<?> getCustomerAppointmentHistory(
            @RequestParam String email,
            HttpServletRequest request
    ) {
        String tenantId = tenantContextResolver.resolveTenantId(request);
        if (email == null || email.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "Email parameter is required."));
        }
        if (auditService != null) {
            Map<String, Object> history = auditService.getCustomerHistoryByEmail(tenantId, email.trim());
            if (history != null) {
                return ResponseEntity.ok(history);
            }
        }
        return ResponseEntity.ok(Map.of(
                "appointments", List.of(),
                "activityLogs", List.of(),
                "reliability", Map.of("totalBooked", 0, "totalConfirmed", 0, "totalCompleted", 0, "totalCancelled", 0, "totalNoShows", 0)
        ));
    }

    /**
     * Tenant-scoped dynamic availability pre-check endpoint.
     * Supports both /api/appointments/availability and /api/appointments/available-slots.
     * Checks available time slots for a given date, duration, turnover buffer, and single or sequential multi-service technicians.
     */
    // Backward-compatible overload for direct Java callers without parallel multi-guest params
    public ResponseEntity<?> getAvailableSlots(
            String date,
            int durationMinutes,
            int bufferMinutes,
            Long techId,
            List<Long> techIds,
            List<Long> serviceIds,
            List<Integer> serviceDurations,
            List<String> serviceTechIds,
            String clientNow,
            HttpServletRequest request
    ) {
        return getAvailableSlots(date, durationMinutes, bufferMinutes, techId, techIds, serviceIds, serviceDurations, serviceTechIds, 1, null, null, clientNow, request);
    }

    @GetMapping({"/availability", "/available-slots"})
    public ResponseEntity<?> getAvailableSlots(
            @RequestParam String date,
            @RequestParam(defaultValue = "45") int durationMinutes,
            @RequestParam(defaultValue = "15") int bufferMinutes,
            @RequestParam(required = false) Long techId,
            @RequestParam(required = false) List<Long> techIds,
            @RequestParam(required = false) List<Long> serviceIds,
            @RequestParam(required = false) List<Integer> serviceDurations,
            @RequestParam(required = false) List<String> serviceTechIds,
            @RequestParam(required = false, defaultValue = "1") int guestCount,
            @RequestParam(required = false) List<Integer> guestDurations,
            @RequestParam(required = false) List<String> guestTechIds,
            @RequestParam(required = false) String clientNow,
            HttpServletRequest request
    ) {
        String tenantId = tenantContextResolver.resolveTenantId(request);

        java.time.LocalDate targetDate;
        try {
            targetDate = java.time.LocalDate.parse(date);
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("message", "Invalid date format. Expected YYYY-MM-DD."));
        }

        // Closed day check: Sundays are closed (dayOfWeek == 7)
        if (targetDate.getDayOfWeek() == java.time.DayOfWeek.SUNDAY) {
            return ResponseEntity.ok(Map.of(
                    "date", date,
                    "isClosed", true,
                    "reason", "Sunday is closed. Store hours: Mon - Sat 10:00 AM - 7:00 PM.",
                    "availableSlots", List.of()
            ));
        }

        LocalDateTime dayStart = targetDate.atTime(10, 0);
        LocalDateTime dayEnd = targetDate.atTime(19, 0);
        int effectiveBuffer = Math.max(0, bufferMinutes);

        // Fetch all active appointments (exclude CANCELLED and NO_SHOW) for this tenant on this date
        List<Appointment> dayAppointments = appointmentRepository.findByTenantIdAndAppointmentTimeBetween(
                tenantId,
                targetDate.atStartOfDay(),
                targetDate.plusDays(1).atStartOfDay()
        ).stream()
         .filter(a -> a.getStatus() != Appointment.AppointmentStatus.CANCELLED
                 && a.getStatus() != Appointment.AppointmentStatus.NO_SHOW)
         .toList();

        // Query technicians who have a marked day-off on this date
        Set<Long> offStaffIds = Collections.emptySet();
        if (staffDayOffRepository != null) {
            offStaffIds = staffDayOffRepository.findAllByTenantIdAndOffDate(tenantId, targetDate).stream()
                    .map(StaffDayOff::getStaffId)
                    .collect(Collectors.toSet());
        }
        final Set<Long> finalOffStaffIds = offStaffIds;

        // Get active tenant technicians and non-off working technicians
        List<UserEntity> tenantTechs = userRepository.findAllByTenantIdAndRole(tenantId, "ROLE_NAIL_TECH");
        Map<Long, UserEntity> techById = new HashMap<>();
        for (UserEntity t : tenantTechs) {
            if (t.getId() != null) techById.put(t.getId(), t);
        }
        List<UserEntity> workingTenantTechs = tenantTechs.stream()
                .filter(t -> t.getId() != null && !finalOffStaffIds.contains(t.getId()))
                .collect(Collectors.toList());

        // Determine which technicians are being checked
        List<UserEntity> targetTechs = new ArrayList<>();
        if (techId != null) {
            userRepository.findByTenantIdAndId(tenantId, techId).ifPresent(targetTechs::add);
        } else if (techIds != null && !techIds.isEmpty()) {
            for (Long tid : techIds) {
                userRepository.findByTenantIdAndId(tenantId, tid).ifPresent(targetTechs::add);
            }
        }

        // If no specific tech requested, "Anyone Available" mode evaluates against all qualified techs who are not OFF
        if (targetTechs.isEmpty() && techId == null && (techIds == null || techIds.isEmpty())) {
            targetTechs.addAll(workingTenantTechs);
        }

        // Flatten any comma-separated values passed in query params
        List<Long> flatServiceIds = new ArrayList<>();
        if (serviceIds != null) {
            for (Object sid : serviceIds) {
                if (sid != null) {
                    for (String part : String.valueOf(sid).split(",")) {
                        try {
                            long p = Long.parseLong(part.trim());
                            if (p > 0) flatServiceIds.add(p);
                        } catch (Exception ignored) {}
                    }
                }
            }
        }

        List<Integer> flatServiceDurations = new ArrayList<>();
        if (serviceDurations != null) {
            for (Object sd : serviceDurations) {
                if (sd != null) {
                    for (String part : String.valueOf(sd).split(",")) {
                        try {
                            int dur = Integer.parseInt(part.trim());
                            if (dur > 0) flatServiceDurations.add(dur);
                        } catch (Exception ignored) {}
                    }
                }
            }
        }

        List<String> flatServiceTechIds = new ArrayList<>();
        if (serviceTechIds != null) {
            for (String st : serviceTechIds) {
                if (st != null) {
                    for (String part : st.split(",")) {
                        flatServiceTechIds.add(part.trim());
                    }
                }
            }
        }

        // Build sequential service segments configuration
        List<ServiceSegmentConfig> segments = new ArrayList<>();
        int segmentCount = 0;
        if (!flatServiceDurations.isEmpty()) {
            segmentCount = flatServiceDurations.size();
        } else if (!flatServiceIds.isEmpty()) {
            segmentCount = flatServiceIds.size();
        } else if (techIds != null && !techIds.isEmpty()) {
            segmentCount = techIds.size();
        } else {
            segmentCount = 1;
        }

        for (int i = 0; i < segmentCount; i++) {
            ServiceSegmentConfig seg = new ServiceSegmentConfig();

            // Service ID
            if (i < flatServiceIds.size()) {
                seg.serviceId = flatServiceIds.get(i);
            }

            // Duration
            if (i < flatServiceDurations.size() && flatServiceDurations.get(i) != null && flatServiceDurations.get(i) > 0) {
                seg.durationMinutes = flatServiceDurations.get(i);
            } else if (seg.serviceId != null) {
                Optional<ServiceEntity> srvOpt = serviceRepository.findByTenantIdAndId(tenantId, seg.serviceId);
                seg.durationMinutes = (srvOpt.isPresent() && srvOpt.get().getDurationMinutes() != null && srvOpt.get().getDurationMinutes() > 0)
                        ? srvOpt.get().getDurationMinutes() : 45;
            } else {
                seg.durationMinutes = (segmentCount == 1) ? Math.max(15, durationMinutes) : 45;
            }

            // Service Name
            if (seg.serviceId != null) {
                Optional<ServiceEntity> srvOpt = serviceRepository.findByTenantIdAndId(tenantId, seg.serviceId);
                seg.serviceName = srvOpt.map(ServiceEntity::getName).orElse("Service " + (i + 1));
            } else {
                seg.serviceName = (segmentCount == 1) ? "Salon Service" : ("Service " + (i + 1));
            }

            // Tech ID
            Long resolvedTid = null;
            if (i < flatServiceTechIds.size()) {
                String raw = flatServiceTechIds.get(i);
                if (raw != null && !raw.isBlank() && !"anyone".equalsIgnoreCase(raw.trim()) && !"null".equalsIgnoreCase(raw.trim())) {
                    try {
                        long parsed = Long.parseLong(raw.trim());
                        if (parsed > 0) resolvedTid = parsed;
                    } catch (NumberFormatException ignored) {}
                }
            } else if (techIds != null && i < techIds.size() && techIds.get(i) != null && techIds.get(i) > 0) {
                resolvedTid = techIds.get(i);
            } else if (techId != null && techId > 0 && (segmentCount == 1 || flatServiceTechIds.isEmpty())) {
                resolvedTid = techId;
            }
            seg.techId = resolvedTid;

            // Tech Name
            if (resolvedTid != null) {
                Optional<UserEntity> uOpt = userRepository.findByTenantIdAndId(tenantId, resolvedTid);
                seg.techName = uOpt.map(u -> (u.getName() != null && !u.getName().isBlank()) ? u.getName() : u.getUsername())
                        .orElse("Specialist #" + resolvedTid);
            } else {
                seg.techName = "Anyone Available";
            }

            segments.add(seg);
        }

        int calculatedSegmentsDuration = segments.stream().mapToInt(seg -> seg.durationMinutes).sum();
        int effectiveDuration = Math.max(Math.max(durationMinutes, calculatedSegmentsDuration), 15);

        // Determine staff assignment mode across all segments:
        // SAME_STAFF (Scenario A): 2+ segments all assigned to the exact same specific technician (merged continuous window)
        // DIFFERENT_STAFF (Scenario B): 2+ segments with different technicians or mixed specific + anyone
        // ANYONE_AVAILABLE: all segments unassigned (Anyone Available)
        Set<Long> distinctSpecificTechIds = segments.stream()
                .map(s -> s.techId)
                .filter(id -> id != null && id > 0)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        boolean anyUnassignedSegment = segments.stream().anyMatch(s -> s.techId == null || s.techId <= 0);
        final boolean isMultiSegment = segments.size() >= 2;
        final boolean allSameSpecificStaff = !distinctSpecificTechIds.isEmpty() && distinctSpecificTechIds.size() == 1 && !anyUnassignedSegment;
        final boolean hasDifferentStaffPerService = isMultiSegment && !allSameSpecificStaff && !distinctSpecificTechIds.isEmpty();
        final String staffAssignmentMode = allSameSpecificStaff
                ? "SAME_STAFF"
                : (hasDifferentStaffPerService ? "DIFFERENT_STAFF" : "ANYONE_AVAILABLE");

        // Determine current real-time clock (prefer clientNow if valid, else server clock)
        LocalDateTime now = LocalDateTime.now();
        if (clientNow != null && !clientNow.isBlank()) {
            try {
                now = LocalDateTime.parse(clientNow.trim());
            } catch (Exception ignored) {
            }
        }

        // Load per-tenant configurable closing cutoffs (defaults: 30m grace, 30m last intake before close)
        int[] tenantCutoffs = resolveClosingCutoffs(tenantId);
        int closingGraceMins = tenantCutoffs[0];
        int lastIntakeBeforeCloseMins = tenantCutoffs[1];
        LocalDateTime lastIntakeDateTime = dayEnd.minusMinutes(lastIntakeBeforeCloseMins);
        LocalDateTime hardFinishDateTime = dayEnd.plusMinutes(closingGraceMins);

        // Flatten optional multi-guest parallel track parameters
        List<Integer> flatGuestDurations = new ArrayList<>();
        if (guestDurations != null) {
            for (Object gd : guestDurations) {
                if (gd != null) {
                    for (String part : String.valueOf(gd).split(",")) {
                        try {
                            int dur = Integer.parseInt(part.trim());
                            if (dur > 0) flatGuestDurations.add(dur);
                        } catch (Exception ignored) {}
                    }
                }
            }
        }
        List<String> flatGuestTechIds = new ArrayList<>();
        if (guestTechIds != null) {
            for (String gt : guestTechIds) {
                if (gt != null) {
                    for (String part : gt.split(",")) {
                        flatGuestTechIds.add(part.trim());
                    }
                }
            }
        }

        int effectiveGuestCount = Math.max(guestCount, Math.max(flatGuestDurations.size(), flatGuestTechIds.size()));
        if (effectiveGuestCount > 1) {
            // ==================== PARALLEL MULTI-GUEST AVAILABILITY ENGINE ====================
            // Multiple guests book together starting simultaneously at candidate slot T across N distinct technicians.
            class ParallelGuestTrack {
                int guestNumber;
                int durationMinutes;
                Long requestedTechId;
                String requestedTechName;
            }

            List<ParallelGuestTrack> guestTracks = new ArrayList<>();
            for (int g = 0; g < effectiveGuestCount; g++) {
                ParallelGuestTrack track = new ParallelGuestTrack();
                track.guestNumber = g + 1;
                track.durationMinutes = (g < flatGuestDurations.size() && flatGuestDurations.get(g) > 0)
                        ? flatGuestDurations.get(g)
                        : Math.max(15, durationMinutes);
                Long reqTid = null;
                if (g < flatGuestTechIds.size()) {
                    String raw = flatGuestTechIds.get(g);
                    if (raw != null && !raw.isBlank() && !"anyone".equalsIgnoreCase(raw) && !"null".equalsIgnoreCase(raw)) {
                        try {
                            long parsed = Long.parseLong(raw);
                            if (parsed > 0) reqTid = parsed;
                        } catch (NumberFormatException ignored) {}
                    }
                }
                track.requestedTechId = reqTid;
                if (reqTid != null) {
                    UserEntity u = techById.get(reqTid);
                    if (u == null) {
                        u = userRepository.findByTenantIdAndId(tenantId, reqTid).orElse(null);
                        if (u != null) techById.put(reqTid, u);
                    }
                    track.requestedTechName = (u != null && u.getName() != null && !u.getName().isBlank())
                            ? u.getName()
                            : (u != null ? u.getUsername() : ("Specialist #" + reqTid));
                } else {
                    track.requestedTechName = "Anyone Available";
                }
                guestTracks.add(track);
            }

            int maxGuestDur = guestTracks.stream().mapToInt(gt -> gt.durationMinutes).max().orElse(Math.max(15, durationMinutes));
            List<Map<String, Object>> parallelSlotResults = new ArrayList<>();

            for (int hour = 10; hour <= 19; hour++) {
                int maxMin = (hour == 19) ? 0 : 45;
                for (int min = 0; min <= maxMin; min += 15) {
                    LocalDateTime slotStart = targetDate.atTime(hour, min);
                    LocalDateTime slotEnd = slotStart.plusMinutes(maxGuestDur);

                    if (slotStart.isAfter(lastIntakeDateTime) || slotEnd.isAfter(hardFinishDateTime)) {
                        continue;
                    }

                    boolean isPast = false;
                    if (targetDate.isEqual(now.toLocalDate())) {
                        if (!slotStart.isAfter(now.plusMinutes(15))) {
                            isPast = true;
                        }
                    } else if (targetDate.isBefore(now.toLocalDate())) {
                        isPast = true;
                    }

                    String hh = String.format("%02d", hour);
                    String mm = String.format("%02d", min);
                    String value24 = hh + ":" + mm + ":00";
                    String label12 = formatTime12Hour(slotStart);
                    String endValue24 = String.format("%02d:%02d:00", slotEnd.getHour(), slotEnd.getMinute());
                    String endLabel12 = formatTime12Hour(slotEnd);
                    String timeRangeLabel = label12 + " – " + endLabel12;

                    boolean slotAvailable = !isPast;
                    Set<Long> claimedTechIds = new LinkedHashSet<>();
                    List<String> conflictMessages = new ArrayList<>();
                    String staffBookedDesc = null;
                    Map<Integer, Map<String, Object>> breakdownByGuest = new LinkedHashMap<>();

                    // Phase A: Validate & reserve all specific-technician guests first
                    for (ParallelGuestTrack track : guestTracks) {
                        if (track.requestedTechId == null) continue;
                        LocalDateTime gEnd = slotStart.plusMinutes(track.durationMinutes);
                        long tid = track.requestedTechId;
                        UserEntity techObj = techById.get(tid);

                        boolean gAvail = true;
                        String gMsg;
                        if (claimedTechIds.contains(tid)) {
                            gAvail = false;
                            slotAvailable = false;
                            gMsg = track.requestedTechName + " is already assigned to another guest at " + label12;
                            conflictMessages.add(gMsg);
                            if (staffBookedDesc == null) staffBookedDesc = track.requestedTechName + " already assigned";
                        } else if (finalOffStaffIds.contains(tid)) {
                            gAvail = false;
                            slotAvailable = false;
                            gMsg = "Guest " + track.guestNumber + " — " + track.requestedTechName + " is OFF on this date";
                            conflictMessages.add(gMsg);
                            if (staffBookedDesc == null) staffBookedDesc = track.requestedTechName + " is OFF";
                        } else if (!isWithinTechShift(techObj, slotStart, gEnd, closingGraceMins, lastIntakeBeforeCloseMins, true)) {
                            gAvail = false;
                            slotAvailable = false;
                            gMsg = "Guest " + track.guestNumber + " — " + track.requestedTechName + " works " + formatShiftRange(techObj);
                            conflictMessages.add(gMsg);
                            if (staffBookedDesc == null) staffBookedDesc = track.requestedTechName + " outside shift";
                        } else {
                            boolean techBusy = dayAppointments.stream().anyMatch(a ->
                                    a.getNailTech() != null &&
                                    a.getNailTech().getId() != null &&
                                    a.getNailTech().getId().equals(tid) &&
                                    hasOverlapWithBuffer(a, slotStart, gEnd, effectiveBuffer)
                            );
                            if (techBusy) {
                                gAvail = false;
                                slotAvailable = false;
                                gMsg = "Guest " + track.guestNumber + " — " + track.requestedTechName + " is booked at " + label12;
                                conflictMessages.add(gMsg);
                                if (staffBookedDesc == null) staffBookedDesc = track.requestedTechName + " booked";
                            } else {
                                claimedTechIds.add(tid);
                                gMsg = "Guest " + track.guestNumber + ": " + track.requestedTechName + " (" + label12 + " – " + formatTime12Hour(gEnd) + ")";
                            }
                        }

                        Map<String, Object> gb = new LinkedHashMap<>();
                        gb.put("guestNumber", track.guestNumber);
                        gb.put("durationMinutes", track.durationMinutes);
                        gb.put("windowStart", label12);
                        gb.put("windowEnd", formatTime12Hour(gEnd));
                        gb.put("techId", tid);
                        gb.put("techName", track.requestedTechName);
                        gb.put("isAnyoneAvailable", false);
                        gb.put("available", gAvail);
                        gb.put("message", gMsg);
                        breakdownByGuest.put(track.guestNumber, gb);
                    }

                    // Phase B: Match "Anyone Available" guests (longest duration first) to N distinct unclaimed free technicians
                    // while reserving capacity for any unassigned ("Anyone Available") bookings already in the queue.
                    List<ParallelGuestTrack> anyoneTracks = guestTracks.stream()
                            .filter(gt -> gt.requestedTechId == null)
                            .sorted((a, b) -> Integer.compare(b.durationMinutes, a.durationMinutes))
                            .collect(Collectors.toList());

                    for (ParallelGuestTrack track : anyoneTracks) {
                        LocalDateTime gEnd = slotStart.plusMinutes(track.durationMinutes);
                        List<UserEntity> candidateFreeTechs = new ArrayList<>();
                        for (UserEntity candidate : workingTenantTechs) {
                            if (candidate.getId() == null || claimedTechIds.contains(candidate.getId())) continue;
                            if (!isWithinTechShift(candidate, slotStart, gEnd, closingGraceMins, lastIntakeBeforeCloseMins, true)) continue;
                            boolean busy = dayAppointments.stream().anyMatch(a ->
                                    a.getNailTech() != null &&
                                    a.getNailTech().getId() != null &&
                                    a.getNailTech().getId().equals(candidate.getId()) &&
                                    hasOverlapWithBuffer(a, slotStart, gEnd, effectiveBuffer)
                            );
                            if (!busy) {
                                candidateFreeTechs.add(candidate);
                            }
                        }

                        int unassignedOverlap = countOverlappingUnassignedAppointments(slotStart, gEnd, effectiveBuffer, dayAppointments, null);
                        UserEntity matchedTech = (candidateFreeTechs.size() > unassignedOverlap) ? candidateFreeTechs.get(0) : null;

                        boolean gAvail = (matchedTech != null);
                        String gMsg;
                        if (matchedTech != null) {
                            claimedTechIds.add(matchedTech.getId());
                            gMsg = "Guest " + track.guestNumber + ": Anyone Available (Assigned at check-in) (" + label12 + " – " + formatTime12Hour(gEnd) + ")";
                        } else {
                            slotAvailable = false;
                            gMsg = "Need " + effectiveGuestCount + " specialists free simultaneously at " + label12 + " (only " + claimedTechIds.size() + " available)";
                            conflictMessages.add(gMsg);
                            if (staffBookedDesc == null) {
                                staffBookedDesc = "Only " + claimedTechIds.size() + " of " + effectiveGuestCount + " staff free";
                            }
                        }

                        Map<String, Object> gb = new LinkedHashMap<>();
                        gb.put("guestNumber", track.guestNumber);
                        gb.put("durationMinutes", track.durationMinutes);
                        gb.put("windowStart", label12);
                        gb.put("windowEnd", formatTime12Hour(gEnd));
                        gb.put("techId", null);
                        gb.put("techName", "Anyone Available");
                        gb.put("isAnyoneAvailable", true);
                        gb.put("available", gAvail);
                        gb.put("message", gMsg);
                        breakdownByGuest.put(track.guestNumber, gb);
                    }

                    // Order breakdown strictly by guestNumber (Guest 1, Guest 2, ...)
                    List<Map<String, Object>> orderedParallelBreakdown = new ArrayList<>();
                    for (ParallelGuestTrack gt : guestTracks) {
                        Map<String, Object> b = breakdownByGuest.get(gt.guestNumber);
                        if (b != null) orderedParallelBreakdown.add(b);
                    }

                    String conflictReason = isPast
                            ? "Slot has passed"
                            : (!conflictMessages.isEmpty() ? String.join("; ", conflictMessages) : (!slotAvailable ? "Not enough specialists available simultaneously" : null));

                    Map<String, Object> slot = new LinkedHashMap<>();
                    slot.put("value", value24);
                    slot.put("label", label12);
                    slot.put("endValue", endValue24);
                    slot.put("endLabel", endLabel12);
                    slot.put("timeRangeLabel", timeRangeLabel);
                    slot.put("durationMinutes", maxGuestDur);
                    slot.put("bufferMinutes", effectiveBuffer);
                    slot.put("available", slotAvailable);
                    slot.put("isPast", isPast);
                    slot.put("isParallelGroupSlot", true);
                    slot.put("guestCount", effectiveGuestCount);
                    slot.put("parallelGuestBreakdown", orderedParallelBreakdown);
                    if (staffBookedDesc != null) slot.put("staffBookedDesc", staffBookedDesc);
                    if (conflictReason != null) slot.put("reason", conflictReason);
                    parallelSlotResults.add(slot);
                }
            }

            Map<String, Object> earliestParallel = parallelSlotResults.stream()
                    .filter(s -> Boolean.TRUE.equals(s.get("available")))
                    .findFirst()
                    .orElse(null);

            Map<String, Map<String, Object>> staffNextAvailable = new LinkedHashMap<>();
            for (UserEntity tech : tenantTechs) {
                if (tech.getId() == null) continue;
                staffNextAvailable.put(
                        String.valueOf(tech.getId()),
                        computeRealNextAvailableForTech(tenantId, tech, maxGuestDur, effectiveBuffer, now, targetDate, dayAppointments, finalOffStaffIds)
                );
            }

            Map<String, Object> parallelResponse = new LinkedHashMap<>();
            parallelResponse.put("date", date);
            parallelResponse.put("isClosed", false);
            parallelResponse.put("isGroupBooking", true);
            parallelResponse.put("parallelBookingMode", true);
            parallelResponse.put("guestCount", effectiveGuestCount);
            parallelResponse.put("durationMinutes", maxGuestDur);
            parallelResponse.put("bufferMinutes", effectiveBuffer);
            parallelResponse.put("closingTime", "19:00");
            parallelResponse.put("closingGraceMinutes", closingGraceMins);
            parallelResponse.put("lastIntakeBeforeCloseMinutes", lastIntakeBeforeCloseMins);
            parallelResponse.put("lastIntakeTime", lastIntakeDateTime.toLocalTime().toString());
            if (earliestParallel != null) {
                parallelResponse.put("earliestAvailableSlot", earliestParallel);
            }
            parallelResponse.put("staffNextAvailable", staffNextAvailable);
            parallelResponse.put("availableSlots", parallelSlotResults);
            return ResponseEntity.ok(parallelResponse);
        }

        // Generate candidate 15-minute slots from 10:00 AM up to latestAllowedStartTime,
        // enforcing dynamic Closing Grace Window: slotEnd <= closingTime + closingGraceMinutes.
        List<Map<String, Object>> slotResults = new ArrayList<>();

        for (int hour = 10; hour <= 19; hour++) {
            int maxMin = (hour == 19) ? 0 : 45;
            for (int min = 0; min <= maxMin; min += 15) {
                LocalDateTime slotStart = targetDate.atTime(hour, min);
                LocalDateTime slotEnd = slotStart.plusMinutes(effectiveDuration);

                // Dynamic Closing Grace Window & Last-Intake Rule (driven by TenantConfig):
                // 1) !slotStart.isAfter(closingTime - lastIntakeBeforeCloseMinutes)
                // 2) !slotEnd.isAfter(closingTime + closingGraceMinutes)
                if (slotStart.isAfter(lastIntakeDateTime) || slotEnd.isAfter(hardFinishDateTime)) {
                    continue;
                }

                // If all segments share a single specific non-off technician (single service OR Scenario A same-staff multi-service)
                // and the combined window falls outside their shift, hide the slot dynamically instead of falsely labeling it "Booked".
                if (allSameSpecificStaff) {
                    long onlyTid = distinctSpecificTechIds.iterator().next();
                    UserEntity onlyTech = techById.get(onlyTid);
                    if (onlyTech == null) {
                        onlyTech = userRepository.findByTenantIdAndId(tenantId, onlyTid).orElse(null);
                        if (onlyTech != null) techById.put(onlyTid, onlyTech);
                    }
                    if (!finalOffStaffIds.contains(onlyTid) && !isWithinTechShift(onlyTech, slotStart, slotEnd, closingGraceMins, lastIntakeBeforeCloseMins, true)) {
                        continue;
                    }
                }

                // Real-Time Today Filter: if date is today, slot must be at least 15 minutes after current local time
                boolean isPast = false;
                if (targetDate.isEqual(now.toLocalDate())) {
                    if (!slotStart.isAfter(now.plusMinutes(15))) {
                        isPast = true;
                    }
                } else if (targetDate.isBefore(now.toLocalDate())) {
                    isPast = true;
                }

                String hh = String.format("%02d", hour);
                String mm = String.format("%02d", min);
                String value24 = hh + ":" + mm + ":00";
                String label12 = formatTime12Hour(slotStart);
                String endValue24 = String.format("%02d:%02d:00", slotEnd.getHour(), slotEnd.getMinute());
                String endLabel12 = formatTime12Hour(slotEnd);
                String timeRangeLabel = label12 + " – " + endLabel12;

                boolean isAvailable = !isPast;
                List<Map<String, Object>> staffBreakdown = new ArrayList<>();
                List<Map<String, Object>> mergedBlocksOutput = new ArrayList<>();
                List<String> conflictMessages = new ArrayList<>();
                String staffBookedDesc = null;

                // Group consecutive segments that share the exact same specific technician into continuous merged blocks:
                // - Scenario A (Tony 30m + Tony 45m) -> 1 merged continuous block [T, T+75m] validated against Tony + buffer at end.
                // - Scenario B (Tony 30m + Jenny 45m) -> 2 independent blocks: Tony [T, T+30m], Jenny [T+30m, T+75m].
                List<List<ServiceSegmentConfig>> contiguousGroups = new ArrayList<>();
                for (ServiceSegmentConfig seg : segments) {
                    if (!contiguousGroups.isEmpty()) {
                        List<ServiceSegmentConfig> prevGroup = contiguousGroups.get(contiguousGroups.size() - 1);
                        Long prevTid = prevGroup.get(0).techId;
                        if (prevTid != null && prevTid > 0 && prevTid.equals(seg.techId)) {
                            prevGroup.add(seg);
                            continue;
                        }
                    }
                    List<ServiceSegmentConfig> newGroup = new ArrayList<>();
                    newGroup.add(seg);
                    contiguousGroups.add(newGroup);
                }

                LocalDateTime segCursor = slotStart;
                for (int gIdx = 0; gIdx < contiguousGroups.size(); gIdx++) {
                    List<ServiceSegmentConfig> group = contiguousGroups.get(gIdx);
                    ServiceSegmentConfig firstSeg = group.get(0);
                    int groupDur = group.stream().mapToInt(s -> s.durationMinutes).sum();
                    LocalDateTime blockStart = segCursor;
                    LocalDateTime blockEnd = blockStart.plusMinutes(groupDur);
                    boolean enforceIntakeOnBlock = (gIdx == 0);
                    String combinedServiceNames = group.stream().map(s -> s.serviceName).collect(Collectors.joining(" + "));

                    boolean blockAvailable = true;
                    String blockBusyWindow = null;
                    String blockNextAvailable = null;
                    String blockMessage = null;

                    if (firstSeg.techId != null && firstSeg.techId > 0) {
                        final long targetTid = firstSeg.techId;
                        UserEntity targetTechObj = techById.get(targetTid);
                        if (targetTechObj == null) {
                            targetTechObj = userRepository.findByTenantIdAndId(tenantId, targetTid).orElse(null);
                            if (targetTechObj != null) techById.put(targetTid, targetTechObj);
                        }
                        if (finalOffStaffIds.contains(targetTid)) {
                            blockAvailable = false;
                            isAvailable = false;
                            blockBusyWindow = "Off on this date";
                            blockNextAvailable = "N/A";
                            blockMessage = combinedServiceNames + " — " + firstSeg.techName + " is OFF on this date";
                            conflictMessages.add(blockMessage);
                            if (staffBookedDesc == null) {
                                staffBookedDesc = firstSeg.techName + " is OFF on this date";
                            }
                        } else if (!isWithinTechShift(targetTechObj, blockStart, blockEnd, closingGraceMins, lastIntakeBeforeCloseMins, enforceIntakeOnBlock)) {
                            blockAvailable = false;
                            isAvailable = false;
                            String shiftLbl = formatShiftRange(targetTechObj);
                            blockBusyWindow = "Outside shift (" + shiftLbl + ")";
                            blockMessage = combinedServiceNames + " — " + firstSeg.techName + " works " + shiftLbl;
                            conflictMessages.add(blockMessage);
                            if (staffBookedDesc == null) {
                                staffBookedDesc = firstSeg.techName + " works " + shiftLbl;
                            }
                        } else {
                            Optional<Appointment> conflictOpt = dayAppointments.stream()
                                    .filter(a -> a.getNailTech() != null &&
                                            a.getNailTech().getId() != null &&
                                            a.getNailTech().getId().equals(targetTid) &&
                                            hasOverlapWithBuffer(a, blockStart, blockEnd, effectiveBuffer))
                                    .findFirst();

                            if (conflictOpt.isPresent()) {
                                blockAvailable = false;
                                isAvailable = false;
                                Appointment ca = conflictOpt.get();
                                LocalDateTime caStart = ca.getAppointmentTime();
                                int caDur = (ca.getService() != null && ca.getService().getDurationMinutes() != null)
                                        ? ca.getService().getDurationMinutes() : 45;
                                LocalDateTime caBusyEnd = caStart.plusMinutes(caDur + effectiveBuffer);

                                // Follow consecutive chain to calculate true next open time
                                LocalDateTime nextOpen = caBusyEnd;
                                boolean chained = true;
                                while (chained) {
                                    final LocalDateTime checkTime = nextOpen;
                                    Optional<Appointment> nextConflict = dayAppointments.stream()
                                            .filter(a -> a.getNailTech() != null &&
                                                    a.getNailTech().getId() != null &&
                                                    a.getNailTech().getId().equals(targetTid))
                                            .filter(a -> a.getAppointmentTime() != null &&
                                                    !a.getAppointmentTime().isAfter(checkTime) &&
                                                    a.getAppointmentTime().plusMinutes(
                                                            (a.getService() != null && a.getService().getDurationMinutes() != null
                                                                    ? a.getService().getDurationMinutes() : 45) + effectiveBuffer
                                                    ).isAfter(checkTime))
                                            .findFirst();
                                    if (nextConflict.isPresent()) {
                                        Appointment nc = nextConflict.get();
                                        int ncDur = (nc.getService() != null && nc.getService().getDurationMinutes() != null)
                                                ? nc.getService().getDurationMinutes() : 45;
                                        nextOpen = nc.getAppointmentTime().plusMinutes(ncDur + effectiveBuffer);
                                    } else {
                                        chained = false;
                                    }
                                }

                                blockBusyWindow = formatTime12Hour(caStart) + " – " + formatTime12Hour(caBusyEnd);
                                LocalDateTime nextOpenEnd = nextOpen.plusMinutes(groupDur);
                                boolean fitsToday = nextOpen.toLocalDate().equals(targetDate)
                                        && !nextOpenEnd.isAfter(hardFinishDateTime)
                                        && (!enforceIntakeOnBlock || !nextOpen.isAfter(lastIntakeDateTime))
                                        && isWithinTechShift(targetTechObj, nextOpen, nextOpenEnd, closingGraceMins, lastIntakeBeforeCloseMins, enforceIntakeOnBlock);
                                blockNextAvailable = fitsToday ? formatTime12Hour(nextOpen) : "Tomorrow";

                                blockMessage = fitsToday
                                        ? (combinedServiceNames + " — " + firstSeg.techName + ": Booked " + blockBusyWindow + " (Next available: " + blockNextAvailable + ")")
                                        : (combinedServiceNames + " — " + firstSeg.techName + " is fully booked today (Next available: Tomorrow)");
                                conflictMessages.add(blockMessage);
                                if (staffBookedDesc == null) {
                                    staffBookedDesc = firstSeg.techName + " booked " + blockBusyWindow;
                                }
                            } else {
                                blockMessage = combinedServiceNames + " — " + firstSeg.techName + ": Available " + formatTime12Hour(blockStart) + " – " + formatTime12Hour(blockEnd);
                            }
                        }
                    } else {
                        // "Anyone Available": check if at least one qualified non-off technician is within shift and free
                        // after accounting for unassigned ("Anyone Available") queue capacity at this window
                        List<UserEntity> freeTechsForBlock = workingTenantTechs.stream()
                                .filter(t -> isWithinTechShift(t, blockStart, blockEnd, closingGraceMins, lastIntakeBeforeCloseMins, enforceIntakeOnBlock))
                                .filter(t -> dayAppointments.stream().noneMatch(a ->
                                        a.getNailTech() != null &&
                                        a.getNailTech().getId() != null &&
                                        a.getNailTech().getId().equals(t.getId()) &&
                                        hasOverlapWithBuffer(a, blockStart, blockEnd, effectiveBuffer)
                                ))
                                .collect(Collectors.toList());
                        int unassignedOverlap = countOverlappingUnassignedAppointments(blockStart, blockEnd, effectiveBuffer, dayAppointments, null);
                        boolean atLeastOneFree = (freeTechsForBlock.size() - unassignedOverlap) >= 1;
                        if (!atLeastOneFree) {
                            blockAvailable = false;
                            isAvailable = false;
                            blockMessage = combinedServiceNames + " — Anyone Available: All specialists " + (workingTenantTechs.isEmpty() ? "off" : "booked") + " at " + formatTime12Hour(blockStart);
                            conflictMessages.add(blockMessage);
                            if (staffBookedDesc == null) {
                                staffBookedDesc = "All staff booked";
                            }
                        } else {
                            blockMessage = combinedServiceNames + " — Anyone Available: Specialist available " + formatTime12Hour(blockStart) + " – " + formatTime12Hour(blockEnd);
                        }
                    }

                    // Emit merged block entry
                    Map<String, Object> mergedBlockMap = new LinkedHashMap<>();
                    mergedBlockMap.put("techId", firstSeg.techId);
                    mergedBlockMap.put("techName", firstSeg.techName);
                    mergedBlockMap.put("serviceNames", group.stream().map(s -> s.serviceName).collect(Collectors.toList()));
                    mergedBlockMap.put("combinedLabel", combinedServiceNames);
                    mergedBlockMap.put("durationMinutes", groupDur);
                    mergedBlockMap.put("windowStart", formatTime12Hour(blockStart));
                    mergedBlockMap.put("windowEnd", formatTime12Hour(blockEnd));
                    mergedBlockMap.put("windowStart24", String.format("%02d:%02d:00", blockStart.getHour(), blockStart.getMinute()));
                    mergedBlockMap.put("windowEnd24", String.format("%02d:%02d:00", blockEnd.getHour(), blockEnd.getMinute()));
                    mergedBlockMap.put("merged", group.size() > 1);
                    mergedBlockMap.put("available", blockAvailable);
                    mergedBlocksOutput.add(mergedBlockMap);

                    // Emit individual segment breakdown entries preserving exact sequential sub-windows
                    LocalDateTime innerCursor = blockStart;
                    for (ServiceSegmentConfig seg : group) {
                        LocalDateTime segStart = innerCursor;
                        LocalDateTime segEnd = segStart.plusMinutes(seg.durationMinutes);
                        innerCursor = segEnd;

                        Map<String, Object> segMap = new LinkedHashMap<>();
                        segMap.put("serviceId", seg.serviceId);
                        segMap.put("serviceName", seg.serviceName);
                        segMap.put("durationMinutes", seg.durationMinutes);
                        segMap.put("techId", seg.techId);
                        segMap.put("techName", seg.techName);
                        segMap.put("windowStart", formatTime12Hour(segStart));
                        segMap.put("windowEnd", formatTime12Hour(segEnd));
                        segMap.put("windowStart24", String.format("%02d:%02d:00", segStart.getHour(), segStart.getMinute()));
                        segMap.put("windowEnd24", String.format("%02d:%02d:00", segEnd.getHour(), segEnd.getMinute()));
                        segMap.put("available", blockAvailable);
                        segMap.put("busyWindow", blockBusyWindow);
                        segMap.put("nextAvailable", blockNextAvailable);
                        segMap.put("message", blockMessage);
                        staffBreakdown.add(segMap);
                    }

                    segCursor = blockEnd;
                }

                String conflictReason = null;
                if (isPast) {
                    conflictReason = "Slot has passed";
                } else if (!conflictMessages.isEmpty()) {
                    conflictReason = String.join("; ", conflictMessages);
                } else if (!isAvailable) {
                    conflictReason = "Booked";
                }

                Map<String, Object> slot = new LinkedHashMap<>();
                slot.put("value", value24);
                slot.put("label", label12);
                slot.put("endValue", endValue24);
                slot.put("endLabel", endLabel12);
                slot.put("timeRangeLabel", timeRangeLabel);
                slot.put("durationMinutes", effectiveDuration);
                slot.put("bufferMinutes", effectiveBuffer);
                slot.put("available", isAvailable);
                slot.put("isPast", isPast);
                slot.put("staffAssignmentMode", staffAssignmentMode);
                slot.put("isMergedSameStaff", allSameSpecificStaff && isMultiSegment);
                slot.put("mergedBlocks", mergedBlocksOutput);
                slot.put("staffBreakdown", staffBreakdown);
                if (staffBookedDesc != null) {
                    slot.put("staffBookedDesc", staffBookedDesc);
                }
                if (conflictReason != null) {
                    slot.put("reason", conflictReason);
                }
                slotResults.add(slot);
            }
        }

        // Identify earliest valid sequential window
        Map<String, Object> earliestSlot = slotResults.stream()
                .filter(s -> Boolean.TRUE.equals(s.get("available")))
                .findFirst()
                .orElse(null);

        // Collect distinct staff conflict breakdowns for unbookable slots
        List<Map<String, Object>> staffConflicts = new ArrayList<>();
        for (Map<String, Object> s : slotResults) {
            if (!Boolean.TRUE.equals(s.get("available")) && !Boolean.TRUE.equals(s.get("isPast"))) {
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> bList = (List<Map<String, Object>>) s.get("staffBreakdown");
                if (bList != null && bList.stream().anyMatch(b -> Boolean.FALSE.equals(b.get("available")))) {
                    Map<String, Object> sc = new LinkedHashMap<>();
                    sc.put("time", s.get("label"));
                    sc.put("value", s.get("value"));
                    sc.put("timeRangeLabel", s.get("timeRangeLabel"));
                    sc.put("staffBookedDesc", s.get("staffBookedDesc"));
                    sc.put("reason", s.get("reason"));
                    sc.put("breakdown", bList);
                    staffConflicts.add(sc);
                }
            }
        }

        // Build per-service availability breakdown allowing customers to choose each staff/service timeslot
        List<Map<String, Object>> servicesAvailability = new ArrayList<>();
        for (ServiceSegmentConfig seg : segments) {
            List<Map<String, Object>> segSlots = new ArrayList<>();
            int segDur = seg.durationMinutes;

            for (int hour = 10; hour <= 19; hour++) {
                int maxMin = (hour == 19) ? 0 : 45;
                for (int min = 0; min <= maxMin; min += 15) {
                    LocalDateTime segStart = targetDate.atTime(hour, min);
                    LocalDateTime segEnd = segStart.plusMinutes(segDur);

                    // Dynamic Closing Grace Window & Last Intake (driven by TenantConfig)
                    if (segStart.isAfter(lastIntakeDateTime) || segEnd.isAfter(hardFinishDateTime)) {
                        continue;
                    }

                    // If a specific non-off technician is assigned to this segment and slot is outside their shift,
                    // omit the slot instead of falsely marking it "Booked".
                    if (seg.techId != null && seg.techId > 0 && !finalOffStaffIds.contains(seg.techId)) {
                        UserEntity segTechObj = techById.get(seg.techId);
                        if (segTechObj == null) {
                            segTechObj = userRepository.findByTenantIdAndId(tenantId, seg.techId).orElse(null);
                            if (segTechObj != null) techById.put(seg.techId, segTechObj);
                        }
                        if (!isWithinTechShift(segTechObj, segStart, segEnd, closingGraceMins, lastIntakeBeforeCloseMins)) {
                            continue;
                        }
                    }

                    boolean isPast = false;
                    if (targetDate.isEqual(now.toLocalDate())) {
                        if (!segStart.isAfter(now.plusMinutes(15))) {
                            isPast = true;
                        }
                    } else if (targetDate.isBefore(now.toLocalDate())) {
                        isPast = true;
                    }

                    String hh = String.format("%02d", hour);
                    String mm = String.format("%02d", min);
                    String val24 = hh + ":" + mm + ":00";
                    String lbl12 = formatTime12Hour(segStart);
                    String endVal24 = String.format("%02d:%02d:00", segEnd.getHour(), segEnd.getMinute());
                    String endLbl12 = formatTime12Hour(segEnd);
                    String rngLabel = lbl12 + " – " + endLbl12;

                    boolean segAvailable = !isPast;
                    String busyWindow = null;
                    String nextAvail = null;
                    List<String> freeSpecialists = new ArrayList<>();

                    // Check which specialists are free at this exact slot (excluding off specialists)
                    for (UserEntity tech : workingTenantTechs) {
                        boolean techFree = isWithinTechShift(tech, segStart, segEnd) && dayAppointments.stream().noneMatch(a ->
                                a.getNailTech() != null &&
                                a.getNailTech().getId() != null &&
                                a.getNailTech().getId().equals(tech.getId()) &&
                                hasOverlapWithBuffer(a, segStart, segEnd, effectiveBuffer)
                        );
                        if (techFree) {
                            String tName = (tech.getName() != null && !tech.getName().isBlank()) ? tech.getName() : tech.getUsername();
                            freeSpecialists.add(tName);
                        }
                    }
                    int unassignedOverlap = countOverlappingUnassignedAppointments(segStart, segEnd, effectiveBuffer, dayAppointments, null);
                    boolean anyoneAvailableAtSlot = (freeSpecialists.size() - unassignedOverlap) >= 1;
                    String statusMessage;

                    if (seg.techId != null && seg.techId > 0) {
                        final long targetTid = seg.techId;
                        UserEntity targetTechObj = techById.get(targetTid);
                        if (targetTechObj == null) {
                            targetTechObj = userRepository.findByTenantIdAndId(tenantId, targetTid).orElse(null);
                            if (targetTechObj != null) techById.put(targetTid, targetTechObj);
                        }
                        if (finalOffStaffIds.contains(targetTid)) {
                            segAvailable = false;
                            busyWindow = "Off on this date";
                            nextAvail = "N/A";
                            if (anyoneAvailableAtSlot) {
                                statusMessage = seg.techName + " is OFF on this date. Choose Anyone Available at " + lbl12 + " or pick another date.";
                            } else {
                                statusMessage = seg.techName + " is OFF on this date.";
                            }
                        } else if (!isWithinTechShift(targetTechObj, segStart, segEnd)) {
                            segAvailable = false;
                            String shiftLbl = formatShiftRange(targetTechObj);
                            busyWindow = "Outside shift (" + shiftLbl + ")";
                            statusMessage = seg.techName + " works " + shiftLbl + ".";
                        } else {
                            Optional<Appointment> conflictOpt = dayAppointments.stream()
                                    .filter(a -> a.getNailTech() != null &&
                                            a.getNailTech().getId() != null &&
                                            a.getNailTech().getId().equals(targetTid) &&
                                            hasOverlapWithBuffer(a, segStart, segEnd, effectiveBuffer))
                                    .findFirst();

                            if (conflictOpt.isPresent()) {
                                segAvailable = false;
                                Appointment ca = conflictOpt.get();
                                LocalDateTime caStart = ca.getAppointmentTime();
                                int caDur = (ca.getService() != null && ca.getService().getDurationMinutes() != null)
                                        ? ca.getService().getDurationMinutes() : 45;
                                LocalDateTime caBusyEnd = caStart.plusMinutes(caDur + effectiveBuffer);

                                LocalDateTime nextOpen = caBusyEnd;
                                boolean chained = true;
                                while (chained) {
                                    final LocalDateTime checkTime = nextOpen;
                                    Optional<Appointment> nextConflict = dayAppointments.stream()
                                            .filter(a -> a.getNailTech() != null &&
                                                    a.getNailTech().getId() != null &&
                                                    a.getNailTech().getId().equals(targetTid))
                                            .filter(a -> a.getAppointmentTime() != null &&
                                                    !a.getAppointmentTime().isAfter(checkTime) &&
                                                    a.getAppointmentTime().plusMinutes(
                                                            (a.getService() != null && a.getService().getDurationMinutes() != null
                                                                    ? a.getService().getDurationMinutes() : 45) + effectiveBuffer
                                                    ).isAfter(checkTime))
                                            .findFirst();
                                    if (nextConflict.isPresent()) {
                                        Appointment nc = nextConflict.get();
                                        int ncDur = (nc.getService() != null && nc.getService().getDurationMinutes() != null)
                                                ? nc.getService().getDurationMinutes() : 45;
                                        nextOpen = nc.getAppointmentTime().plusMinutes(ncDur + effectiveBuffer);
                                    } else {
                                        chained = false;
                                    }
                                }

                                busyWindow = formatTime12Hour(caStart) + " – " + formatTime12Hour(caBusyEnd);
                                LocalDateTime nextOpenEnd = nextOpen.plusMinutes(segDur);
                                boolean fitsToday = nextOpen.toLocalDate().equals(targetDate)
                                        && !nextOpenEnd.toLocalTime().isAfter(LocalTime.of(19, 0))
                                        && !nextOpen.toLocalTime().isAfter(LocalTime.of(18, 45))
                                        && isWithinTechShift(targetTechObj, nextOpen, nextOpenEnd);
                                nextAvail = fitsToday ? formatTime12Hour(nextOpen) : "Tomorrow";

                                if (!fitsToday) {
                                    statusMessage = seg.techName + " is fully booked today. Next available is Tomorrow.";
                                } else if (anyoneAvailableAtSlot) {
                                    statusMessage = seg.techName + " is booked at this time. The next available is " + nextAvail + ", or choose Anyone Available at " + lbl12;
                                } else {
                                    statusMessage = seg.techName + " is booked at this time. The next available is " + nextAvail + " (all specialists booked at " + lbl12 + ")";
                                }
                            } else {
                                statusMessage = seg.serviceName + " — " + seg.techName + ": Available at " + lbl12;
                            }
                        }
                    } else {
                        // "Anyone Available" mode
                        if (!anyoneAvailableAtSlot) {
                            segAvailable = false;
                            statusMessage = workingTenantTechs.isEmpty() ? "All specialists are off on this date" : ("All specialists booked at " + lbl12);
                        } else {
                            statusMessage = seg.serviceName + ": Specialist available at " + lbl12;
                        }
                    }

                    Map<String, Object> sMap = new LinkedHashMap<>();
                    sMap.put("value", val24);
                    sMap.put("label", lbl12);
                    sMap.put("endValue", endVal24);
                    sMap.put("endLabel", endLbl12);
                    sMap.put("timeRangeLabel", rngLabel);
                    sMap.put("durationMinutes", segDur);
                    sMap.put("available", segAvailable);
                    sMap.put("isPast", isPast);
                    sMap.put("busyWindow", busyWindow);
                    sMap.put("nextAvailable", nextAvail);
                    sMap.put("anyoneAvailableAtSlot", anyoneAvailableAtSlot);
                    sMap.put("freeSpecialists", freeSpecialists);
                    sMap.put("statusMessage", statusMessage);
                    segSlots.add(sMap);
                }
            }

            // Reconcile nextAvailable on every booked slot to the exact next real available slot card (or "Tomorrow")
            for (int i = 0; i < segSlots.size(); i++) {
                Map<String, Object> cur = segSlots.get(i);
                if (!Boolean.TRUE.equals(cur.get("available")) && !Boolean.TRUE.equals(cur.get("isPast"))) {
                    String realNext = "Tomorrow";
                    for (int j = i + 1; j < segSlots.size(); j++) {
                        Map<String, Object> cand = segSlots.get(j);
                        if (Boolean.TRUE.equals(cand.get("available")) && !Boolean.TRUE.equals(cand.get("isPast"))) {
                            realNext = String.valueOf(cand.get("label"));
                            break;
                        }
                    }
                    cur.put("nextAvailable", realNext);
                }
            }

            Map<String, Object> segRes = new LinkedHashMap<>();
            segRes.put("serviceId", seg.serviceId);
            segRes.put("serviceName", seg.serviceName);
            segRes.put("durationMinutes", seg.durationMinutes);
            segRes.put("techId", seg.techId);
            segRes.put("techName", seg.techName);
            segRes.put("slots", segSlots);
            segRes.put("availableSlots", segSlots.stream().filter(s -> Boolean.TRUE.equals(s.get("available"))).toList());
            servicesAvailability.add(segRes);
        }

        // Compute real per-technician Next Available slot from actual PostgreSQL appointments (today first, then upcoming open days)
        Map<String, Map<String, Object>> staffNextAvailable = new LinkedHashMap<>();
        for (UserEntity tech : tenantTechs) {
            if (tech.getId() == null) continue;
            Map<String, Object> nextInfo = computeRealNextAvailableForTech(
                    tenantId, tech, effectiveDuration, effectiveBuffer, now, targetDate, dayAppointments, finalOffStaffIds
            );
            staffNextAvailable.put(String.valueOf(tech.getId()), nextInfo);
        }

        // Also reconcile nextAvailable on combined slotResults and staffConflicts to exact next real available slot card (or real future open day)
        String fallbackNextLabel = "Tomorrow";
        if (segments.size() == 1 && segments.get(0).techId != null && segments.get(0).techId > 0) {
            Map<String, Object> tInfo = staffNextAvailable.get(String.valueOf(segments.get(0).techId));
            if (tInfo != null && tInfo.get("nextAvailableShort") != null) {
                fallbackNextLabel = String.valueOf(tInfo.get("nextAvailableShort"));
            }
        }
        for (int i = 0; i < slotResults.size(); i++) {
            Map<String, Object> cur = slotResults.get(i);
            if (!Boolean.TRUE.equals(cur.get("available")) && !Boolean.TRUE.equals(cur.get("isPast"))) {
                String realNext = fallbackNextLabel;
                for (int j = i + 1; j < slotResults.size(); j++) {
                    Map<String, Object> cand = slotResults.get(j);
                    if (Boolean.TRUE.equals(cand.get("available")) && !Boolean.TRUE.equals(cand.get("isPast"))) {
                        realNext = String.valueOf(cand.get("label"));
                        break;
                    }
                }
                cur.put("nextAvailable", realNext);
                Object breakdownObj = cur.get("staffBreakdown");
                if (breakdownObj instanceof List<?> bList) {
                    for (Object bItem : bList) {
                        if (bItem instanceof Map<?, ?> bMap) {
                            @SuppressWarnings("unchecked")
                            Map<String, Object> bm = (Map<String, Object>) bMap;
                            if (!Boolean.TRUE.equals(bm.get("available"))) {
                                bm.put("nextAvailable", realNext);
                            }
                        }
                    }
                }
            }
        }

        Map<String, Object> responseBody = new LinkedHashMap<>();
        responseBody.put("date", date);
        responseBody.put("isClosed", false);
        responseBody.put("durationMinutes", effectiveDuration);
        responseBody.put("bufferMinutes", effectiveBuffer);
        responseBody.put("closingTime", "19:00");
        responseBody.put("closingGraceMinutes", closingGraceMins);
        responseBody.put("lastIntakeBeforeCloseMinutes", lastIntakeBeforeCloseMins);
        responseBody.put("lastIntakeTime", lastIntakeDateTime.toLocalTime().toString());
        responseBody.put("staffAssignmentMode", staffAssignmentMode);
        responseBody.put("allSameStaff", allSameSpecificStaff);
        responseBody.put("hasDifferentStaffPerService", hasDifferentStaffPerService);
        if (earliestSlot != null) {
            responseBody.put("earliestAvailableSlot", earliestSlot);
        }
        responseBody.put("staffNextAvailable", staffNextAvailable);
        responseBody.put("staffConflicts", staffConflicts);
        responseBody.put("servicesAvailability", servicesAvailability);
        responseBody.put("availableSlots", slotResults);

        return ResponseEntity.ok(responseBody);
    }

    private String formatTime12Hour(LocalDateTime dt) {
        int hour = dt.getHour();
        int min = dt.getMinute();
        String period = hour >= 12 ? "PM" : "AM";
        int hour12 = hour > 12 ? hour - 12 : (hour == 0 ? 12 : hour);
        return String.format("%d:%02d %s", hour12, min, period);
    }

    private boolean hasOverlap(Appointment a, LocalDateTime slotStart, LocalDateTime slotEnd) {
        return hasOverlapWithBuffer(a, slotStart, slotEnd, 0);
    }

    private boolean hasOverlapWithBuffer(Appointment a, LocalDateTime slotStart, LocalDateTime slotEnd, int bufferMinutes) {
        if (a.getAppointmentTime() == null) return false;
        LocalDateTime apptStart = a.getAppointmentTime();
        int apptDuration = (a.getService() != null && a.getService().getDurationMinutes() != null)
                ? a.getService().getDurationMinutes()
                : 45;
        LocalDateTime apptBusyEnd = apptStart.plusMinutes(apptDuration + Math.max(0, bufferMinutes));

        // Direct overlap: candidate slot overlaps existing appointment busy window
        if (slotStart.isBefore(apptBusyEnd) && slotEnd.isAfter(apptStart)) {
            return true;
        }

        // Insufficient lead-time buffer: if candidate slot starts within 15 minutes before an existing appointment,
        // it is impossible for the technician to complete a viable session and prepare for the next client.
        if (bufferMinutes > 0 && slotStart.isBefore(apptStart)) {
            long minutesUntilAppt = java.time.Duration.between(slotStart, apptStart).toMinutes();
            if (minutesUntilAppt <= 15) {
                return true;
            }
        }

        return false;
    }

    private Map<String, Object> computeRealNextAvailableForTech(
            String tenantId,
            UserEntity tech,
            int serviceDurationMinutes,
            int effectiveBuffer,
            LocalDateTime now,
            LocalDate baseDate,
            List<Appointment> baseDateAppointments,
            Set<Long> baseDateOffStaffIds
    ) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("techId", tech.getId());
        info.put("availableToday", false);
        info.put("nextAvailableDate", null);
        info.put("nextAvailableTime", null);
        info.put("nextAvailableText", "No openings in next 14 days");
        info.put("nextAvailableShort", "Tomorrow");

        LocalDate today = now.toLocalDate();
        LocalDate startScanDate = baseDate.isBefore(today) ? today : baseDate;

        for (int dayOffset = 0; dayOffset < 14; dayOffset++) {
            LocalDate scanDate = startScanDate.plusDays(dayOffset);
            if (scanDate.getDayOfWeek() == java.time.DayOfWeek.SUNDAY) {
                continue;
            }

            boolean isOff;
            if (scanDate.equals(baseDate)) {
                isOff = baseDateOffStaffIds != null && baseDateOffStaffIds.contains(tech.getId());
            } else {
                isOff = staffDayOffRepository != null
                        && staffDayOffRepository.existsByTenantIdAndStaffIdAndOffDate(tenantId, tech.getId(), scanDate);
            }
            if (isOff) {
                continue;
            }

            List<Appointment> scanDayAppts;
            if (scanDate.equals(baseDate)) {
                scanDayAppts = baseDateAppointments;
            } else {
                List<Appointment> raw = appointmentRepository.findByTenantIdAndAppointmentTimeBetween(
                        tenantId,
                        scanDate.atStartOfDay(),
                        scanDate.plusDays(1).atStartOfDay()
                );
                scanDayAppts = (raw == null ? Collections.<Appointment>emptyList() : raw).stream()
                        .filter(a -> a.getStatus() != Appointment.AppointmentStatus.CANCELLED
                                && a.getStatus() != Appointment.AppointmentStatus.NO_SHOW)
                        .toList();
            }

            int[] cutoffs = resolveClosingCutoffs(tenantId);
            int graceMins = cutoffs[0];
            int lastIntakeMins = cutoffs[1];
            LocalDateTime lastIntake = scanDate.atTime(19, 0).minusMinutes(lastIntakeMins);
            LocalDateTime hardFinish = scanDate.atTime(19, 0).plusMinutes(graceMins);

            for (int hour = 10; hour <= 19; hour++) {
                int maxMin = (hour == 19) ? 0 : 45;
                for (int min = 0; min <= maxMin; min += 15) {
                    LocalDateTime candStart = scanDate.atTime(hour, min);
                    LocalDateTime candEnd = candStart.plusMinutes(serviceDurationMinutes);

                    if (candStart.isAfter(lastIntake) || candEnd.isAfter(hardFinish)) {
                        continue;
                    }
                    if (scanDate.isEqual(today) && !candStart.isAfter(now.plusMinutes(15))) {
                        continue;
                    }
                    if (!isWithinTechShift(tech, candStart, candEnd, graceMins, lastIntakeMins)) {
                        continue;
                    }

                    boolean hasConflict = scanDayAppts.stream().anyMatch(a ->
                            a.getNailTech() != null &&
                            tech.getId().equals(a.getNailTech().getId()) &&
                            hasOverlapWithBuffer(a, candStart, candEnd, effectiveBuffer)
                    );
                    if (!hasConflict) {
                        String timeLbl = formatTime12Hour(candStart);
                        boolean isToday = scanDate.isEqual(today);
                        String dayShort = scanDate.format(DateTimeFormatter.ofPattern("EEE"));
                        info.put("availableToday", isToday);
                        info.put("nextAvailableDate", scanDate.toString());
                        info.put("nextAvailableTime", timeLbl);
                        info.put("nextAvailableText", isToday
                                ? ("Next available today at " + timeLbl)
                                : ("Next available " + dayShort + " at " + timeLbl));
                        info.put("nextAvailableShort", isToday ? timeLbl : (dayShort + " at " + timeLbl));
                        return info;
                    }
                }
            }
        }

        return info;
    }

    private int[] resolveClosingCutoffs(String tenantId) {
        int grace = 30;
        int lastIntake = 30;
        if (tenantConfigRepository != null && tenantId != null && !tenantId.isBlank()) {
            try {
                Optional<TenantConfig> cfgOpt = tenantConfigRepository.findByTenantKeyIgnoreCase(tenantId.trim());
                if (cfgOpt.isPresent()) {
                    TenantConfig cfg = cfgOpt.get();
                    grace = Math.max(0, Math.min(180, cfg.getClosingGraceMinutes()));
                    lastIntake = Math.max(0, Math.min(180, cfg.getLastIntakeBeforeCloseMinutes()));
                }
            } catch (Exception ignored) {
            }
        }
        return new int[]{grace, lastIntake};
    }

    private boolean isWithinTechShift(UserEntity tech, LocalDateTime slotStart, LocalDateTime slotEnd) {
        String tid = (tech != null && tech.getTenantId() != null) ? tech.getTenantId() : "default";
        int[] cutoffs = resolveClosingCutoffs(tid);
        return isWithinTechShift(tech, slotStart, slotEnd, cutoffs[0], cutoffs[1]);
    }

    private boolean isWithinTechShift(UserEntity tech, LocalDateTime slotStart, LocalDateTime slotEnd, int closingGraceMinutes, int lastIntakeBeforeCloseMinutes) {
        return isWithinTechShift(tech, slotStart, slotEnd, closingGraceMinutes, lastIntakeBeforeCloseMinutes, true);
    }

    private boolean isWithinTechShift(UserEntity tech, LocalDateTime slotStart, LocalDateTime slotEnd, int closingGraceMinutes, int lastIntakeBeforeCloseMinutes, boolean enforceLastIntake) {
        if (slotStart == null || slotEnd == null) return true;
        String startStr = tech != null ? tech.getShiftStartTime() : null;
        String endStr = tech != null ? tech.getShiftEndTime() : null;
        try {
            LocalTime shiftStart = (startStr != null && !startStr.isBlank()) ? LocalTime.parse(startStr.trim()) : LocalTime.of(10, 0);
            LocalTime officialClose = LocalTime.of(19, 0);
            LocalTime latestIntake = officialClose.minusMinutes(Math.max(0, lastIntakeBeforeCloseMinutes));
            LocalTime parsedEnd = (endStr != null && !endStr.isBlank()) ? LocalTime.parse(endStr.trim()) : officialClose;
            LocalTime hardEnd = parsedEnd.equals(officialClose)
                    ? officialClose.plusMinutes(Math.max(0, closingGraceMinutes))
                    : parsedEnd;
            LocalTime reqStart = slotStart.toLocalTime();
            LocalTime reqEnd = slotEnd.toLocalTime();
            if (!slotEnd.toLocalDate().equals(slotStart.toLocalDate())) return false;
            if (enforceLastIntake && reqStart.isAfter(latestIntake)) return false;
            return !reqStart.isBefore(shiftStart) && !reqEnd.isAfter(hardEnd);
        } catch (Exception ignored) {
            return true;
        }
    }

    private String formatShiftRange(UserEntity tech) {
        if (tech == null) return "10:00 AM – 7:00 PM";
        try {
            LocalTime s = (tech.getShiftStartTime() != null && !tech.getShiftStartTime().isBlank())
                    ? LocalTime.parse(tech.getShiftStartTime().trim()) : LocalTime.of(10, 0);
            LocalTime e = (tech.getShiftEndTime() != null && !tech.getShiftEndTime().isBlank())
                    ? LocalTime.parse(tech.getShiftEndTime().trim()) : LocalTime.of(19, 0);
            DateTimeFormatter fmt = DateTimeFormatter.ofPattern("h:mm a");
            return s.format(fmt) + " – " + e.format(fmt);
        } catch (Exception ignored) {
            return "10:00 AM – 7:00 PM";
        }
    }

    private int countOverlappingUnassignedAppointments(
            LocalDateTime start,
            LocalDateTime end,
            int bufferMinutes,
            List<Appointment> dbAppts,
            List<Appointment> batchAppts
    ) {
        int count = 0;
        if (dbAppts != null) {
            count += (int) dbAppts.stream()
                    .filter(a -> a.getStatus() != Appointment.AppointmentStatus.CANCELLED
                            && a.getStatus() != Appointment.AppointmentStatus.NO_SHOW)
                    .filter(a -> a.getNailTech() == null)
                    .filter(a -> hasOverlapWithBuffer(a, start, end, bufferMinutes))
                    .count();
        }
        if (batchAppts != null) {
            count += (int) batchAppts.stream()
                    .filter(a -> a.getStatus() != Appointment.AppointmentStatus.CANCELLED
                            && a.getStatus() != Appointment.AppointmentStatus.NO_SHOW)
                    .filter(a -> a.getNailTech() == null)
                    .filter(a -> hasOverlapWithBuffer(a, start, end, 0))
                    .count();
        }
        return count;
    }

    private boolean isTechBusyAtWindow(
            Long techId,
            LocalDateTime start,
            LocalDateTime end,
            int bufferMinutes,
            List<Appointment> dbAppts,
            List<Appointment> batchAppts
    ) {
        if (techId == null) return false;
        if (dbAppts != null) {
            boolean conflict = dbAppts.stream()
                    .filter(a -> a.getStatus() != Appointment.AppointmentStatus.CANCELLED
                            && a.getStatus() != Appointment.AppointmentStatus.NO_SHOW)
                    .filter(a -> a.getNailTech() != null && techId.equals(a.getNailTech().getId()))
                    .anyMatch(a -> hasOverlapWithBuffer(a, start, end, bufferMinutes));
            if (conflict) return true;
        }
        if (batchAppts != null) {
            // Buffer is 0 for batch appointments (sequential services within the same customer visit)
            return batchAppts.stream()
                    .filter(a -> a.getStatus() != Appointment.AppointmentStatus.CANCELLED
                            && a.getStatus() != Appointment.AppointmentStatus.NO_SHOW)
                    .filter(a -> a.getNailTech() != null && techId.equals(a.getNailTech().getId()))
                    .anyMatch(a -> hasOverlapWithBuffer(a, start, end, 0));
        }
        return false;
    }

    @Transactional
    @PostMapping
    public ResponseEntity<?> bookAppointment(@RequestBody BookingRequestDto bookingRequest, HttpServletRequest request) {
        try {
            return doBookAppointment(bookingRequest, request);
        } catch (DataIntegrityViolationException dive) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("message", "This time slot was just booked by another customer. Please choose another time."));
        }
    }

    private ResponseEntity<?> doBookAppointment(BookingRequestDto bookingRequest, HttpServletRequest request) {
        if (bookingRequest.getAppointmentTime() == null) {
            return ResponseEntity.badRequest().body(Map.of("message", "Please select an appointment date and time."));
        }

        String tenantId = tenantContextResolver.resolveTenantId(request);

        // For manual/walk-in admin overrides, provide friendly defaults if omitted
        if (Boolean.TRUE.equals(bookingRequest.getManualOverride())) {
            if (bookingRequest.getCustomerName() == null || bookingRequest.getCustomerName().isBlank()) {
                bookingRequest.setCustomerName("Walk-In Guest");
            }
            if (bookingRequest.getCustomerEmail() == null || bookingRequest.getCustomerEmail().isBlank()) {
                bookingRequest.setCustomerEmail("walkin@salon.com");
            }
            if (bookingRequest.getCustomerPhone() == null || bookingRequest.getCustomerPhone().isBlank()) {
                bookingRequest.setCustomerPhone("(555) 000-0000");
            }
        }

        List<UserEntity> tenantTechs = userRepository.findAllByTenantIdAndRole(tenantId, "ROLE_NAIL_TECH");
        if (tenantTechs == null) {
            tenantTechs = Collections.emptyList();
        }

        boolean isMultiGuestRequest = bookingRequest.getGuests() != null && !bookingRequest.getGuests().isEmpty();
        boolean isTopLevelMultiService = bookingRequest.getServiceIds() != null && bookingRequest.getServiceIds().size() > 1;

        // Validate technician belongs to active tenant and has no conflict at the requested time slot
        UserEntity resolvedTech = null;
        if (bookingRequest.getNailTech() != null && bookingRequest.getNailTech().getId() != null) {
            Long techId = bookingRequest.getNailTech().getId();
            Optional<UserEntity> tenantTech = userRepository.findByTenantIdAndId(tenantId, techId);
            if (tenantTech.isEmpty()) {
                return ResponseEntity.badRequest().body(Map.of("message", "Selected technician does not belong to this salon."));
            }
            resolvedTech = tenantTech.get();

            if (!Boolean.TRUE.equals(bookingRequest.getManualOverride()) && staffDayOffRepository != null) {
                LocalDate aptDate = bookingRequest.getAppointmentTime().toLocalDate();
                if (staffDayOffRepository.existsByTenantIdAndStaffIdAndOffDate(tenantId, techId, aptDate)) {
                    String sName = (resolvedTech.getName() != null && !resolvedTech.getName().isBlank()) ? resolvedTech.getName() : "Selected specialist";
                    return ResponseEntity.badRequest().body(Map.of("message", sName + " is off on this date. Please choose another specialist or Anyone Available."));
                }
            }

            boolean hasConflict = false;
            // Only perform top-level conflict check for single-guest single-service bookings.
            // Multi-service and multi-guest requests perform per-service specialist scheduling below.
            if (!isMultiGuestRequest && !isTopLevelMultiService && !Boolean.TRUE.equals(bookingRequest.getManualOverride())) {
                boolean exactConflict = appointmentRepository.existsByTenantIdAndNailTechIdAndAppointmentTimeAndStatusNot(
                        tenantId, techId, bookingRequest.getAppointmentTime(), Appointment.AppointmentStatus.CANCELLED);
                if (exactConflict) {
                    hasConflict = true;
                } else {
                    int estDuration = 45;
                    if (bookingRequest.getService() != null && bookingRequest.getService().getId() != null) {
                        estDuration = serviceRepository.findByTenantIdAndId(tenantId, bookingRequest.getService().getId())
                                .map(s -> s.getDurationMinutes() != null && s.getDurationMinutes() > 0 ? s.getDurationMinutes() : 45)
                                .orElse(45);
                    } else if (bookingRequest.getServiceIds() != null && !bookingRequest.getServiceIds().isEmpty()) {
                        estDuration = serviceRepository.findByTenantIdAndId(tenantId, bookingRequest.getServiceIds().get(0))
                                .map(s -> s.getDurationMinutes() != null && s.getDurationMinutes() > 0 ? s.getDurationMinutes() : 45)
                                .orElse(45);
                    }
                    LocalDateTime bookingSlotEnd = bookingRequest.getAppointmentTime().plusMinutes(estDuration);

                    List<Appointment> dayAppts = appointmentRepository.findByTenantIdAndAppointmentTimeBetween(
                            tenantId,
                            bookingRequest.getAppointmentTime().toLocalDate().atStartOfDay(),
                            bookingRequest.getAppointmentTime().toLocalDate().plusDays(1).atStartOfDay()
                    );

                    if (dayAppts != null) {
                        hasConflict = dayAppts.stream()
                                .filter(a -> a.getStatus() != Appointment.AppointmentStatus.CANCELLED)
                                .filter(a -> a.getNailTech() != null && a.getNailTech().getId().equals(techId))
                                .anyMatch(a -> hasOverlapWithBuffer(a, bookingRequest.getAppointmentTime(), bookingSlotEnd, 15));
                    }
                }
            }
            if (hasConflict) {
                return ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(Map.of("message", "This technician is already booked at the selected time slot. Please choose another time or technician."));
            }
        }

        // Branch 1: Multi-guest or multi-service booking flow
        if (isMultiGuestRequest || isTopLevelMultiService) {
            List<BookingRequestDto.GuestBookingItem> guestItems = new ArrayList<>();
            if (isMultiGuestRequest) {
                guestItems.addAll(bookingRequest.getGuests());
            } else {
                BookingRequestDto.GuestBookingItem singleGuest = new BookingRequestDto.GuestBookingItem();
                singleGuest.setGuestNumber(1);
                singleGuest.setCustomerName(bookingRequest.getCustomerName());
                singleGuest.setCustomerPhone(bookingRequest.getCustomerPhone());
                singleGuest.setCustomerEmail(bookingRequest.getCustomerEmail());
                singleGuest.setNotes(bookingRequest.getNotes());
                singleGuest.setServiceIds(bookingRequest.getServiceIds());
                guestItems.add(singleGuest);
            }

            List<Appointment> savedAppointments = new ArrayList<>();
            List<Map<String, Object>> guestReceipts = new ArrayList<>();
            List<Map<String, Object>> responseLineItems = new ArrayList<>();
            BigDecimal grandTotal = BigDecimal.ZERO;
            int totalDurationMinutes = 0;

            int[] tenantCutoffs = resolveClosingCutoffs(tenantId);
            int closingGraceMins = tenantCutoffs[0];
            int lastIntakeBeforeCloseMins = tenantCutoffs[1];

            List<Appointment> dayAppts = appointmentRepository.findByTenantIdAndAppointmentTimeBetween(
                    tenantId,
                    bookingRequest.getAppointmentTime().toLocalDate().atStartOfDay(),
                    bookingRequest.getAppointmentTime().toLocalDate().plusDays(1).atStartOfDay()
            );
            if (dayAppts == null) {
                dayAppts = Collections.emptyList();
            }

            // Two-phase atomic validation: plan and validate ALL guest service line items before persisting ANY row,
            // merging adjacent segments for the same technician (Scenario A) while checking different technicians
            // strictly on their own sub-windows (Scenario B).
            class PlannedBookingLine {
                int guestNumber;
                BookingRequestDto.GuestBookingItem guest;
                Customer guestCustomer;
                ServiceEntity service;
                UserEntity nailTech;
                LocalDateTime startTime;
                LocalDateTime endTime;
                int durationMinutes;
                boolean bookedAsAnyoneAvailable;
                String formattedNotes;
            }

            class PlannedValidationBlock {
                int guestNumber;
                List<PlannedBookingLine> lines;
                LocalDateTime blockStart;
                LocalDateTime blockEnd;
                boolean enforceIntake;
                boolean isSpecificTech;
            }

            final boolean isGroupBooking = guestItems.size() > 1;
            final String sharedGroupBookingId = isGroupBooking
                    ? ("GRP-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase())
                    : null;

            List<PlannedBookingLine> allPlannedLines = new ArrayList<>();
            List<PlannedValidationBlock> allValidationBlocks = new ArrayList<>();
            List<Appointment> simulatedBatchAppts = new ArrayList<>();

            for (int i = 0; i < guestItems.size(); i++) {
                BookingRequestDto.GuestBookingItem guest = guestItems.get(i);
                int guestNum = guest.getGuestNumber() != null ? guest.getGuestNumber() : (i + 1);
                String label = "Guest " + guestNum;

                if (guest.getCustomerName() == null || guest.getCustomerName().isBlank()) {
                    return ResponseEntity.badRequest().body(Map.of("message", label + " name is required."));
                }
                if (guest.getCustomerEmail() != null && !guest.getCustomerEmail().isBlank() && !isValidEmail(guest.getCustomerEmail())) {
                    return ResponseEntity.badRequest().body(Map.of("message", "Please enter a valid email address for " + label + " (e.g. name@example.com)."));
                }
                if (guest.getCustomerPhone() == null || guest.getCustomerPhone().isBlank()) {
                    return ResponseEntity.badRequest().body(Map.of("message", label + " phone number is required."));
                }

                List<Long> requestedServiceIds = extractGuestServiceIds(guest);
                if (requestedServiceIds.isEmpty()) {
                    return ResponseEntity.badRequest().body(Map.of("message", "Please select at least one service for " + label + "."));
                }

                List<ServiceEntity> guestServices = new ArrayList<>();
                BigDecimal guestSubtotal = BigDecimal.ZERO;
                int guestDuration = 0;

                for (Long serviceId : requestedServiceIds) {
                    Optional<ServiceEntity> tenantService = serviceRepository.findByTenantIdAndId(tenantId, serviceId);
                    if (tenantService.isEmpty()) {
                        return ResponseEntity.badRequest().body(Map.of("message", "Selected service does not belong to this salon."));
                    }
                    ServiceEntity srv = tenantService.get();
                    guestServices.add(srv);
                    if (srv.getPrice() != null) {
                        guestSubtotal = guestSubtotal.add(srv.getPrice());
                    }
                    guestDuration += (srv.getDurationMinutes() != null ? srv.getDurationMinutes() : 45);
                }

                Customer guestCustomer = syncCustomerRecord(
                        guest.getCustomerName(),
                        guest.getCustomerEmail(),
                        guest.getCustomerPhone(),
                        tenantId
                );

                // Every guest in a group booking starts in parallel at bookingRequest.getAppointmentTime()
                LocalDateTime currentServiceStart = bookingRequest.getAppointmentTime();
                List<PlannedBookingLine> guestPlannedLines = new ArrayList<>();

                for (ServiceEntity srv : guestServices) {
                    int totalSrvDuration = (srv.getDurationMinutes() != null && srv.getDurationMinutes() > 0) ? srv.getDurationMinutes() : 45;
                    Map<String, String> timeSlots = (guest.getServiceTimeSlots() != null && !guest.getServiceTimeSlots().isEmpty())
                            ? guest.getServiceTimeSlots()
                            : bookingRequest.getServiceTimeSlots();

                    // Detect combo split keys (e.g., "10_mani", "10_pedi") so each combo component can have its own specialist & time slot
                    Set<String> splitKeys = new LinkedHashSet<>();
                    if (srv.getId() != null) {
                        String prefix = srv.getId() + "_";
                        if (guest.getServiceStaffAssignments() != null) {
                            for (String k : guest.getServiceStaffAssignments().keySet()) {
                                if (k != null && k.startsWith(prefix)) splitKeys.add(k);
                            }
                        }
                        if (timeSlots != null) {
                            for (String k : timeSlots.keySet()) {
                                if (k != null && k.startsWith(prefix)) splitKeys.add(k);
                            }
                        }
                    }
                    List<String> keysToSchedule = splitKeys.size() >= 2
                            ? new ArrayList<>(splitKeys)
                            : Collections.singletonList(srv.getId() != null ? String.valueOf(srv.getId()) : "");

                    for (int partIdx = 0; partIdx < keysToSchedule.size(); partIdx++) {
                        String srvKey = keysToSchedule.get(partIdx);
                        boolean isComboPart = splitKeys.size() >= 2;
                        int srvDuration = totalSrvDuration;
                        String comboPartTag = null;
                        if (isComboPart) {
                            String suffix = srvKey.substring((srv.getId() + "_").length()).toLowerCase();
                            if ("mani".equals(suffix)) {
                                srvDuration = Math.max(20, (int) (Math.round((totalSrvDuration * 0.45) / 5.0) * 5));
                                comboPartTag = "[Combo: Manicure]";
                            } else if ("pedi".equals(suffix)) {
                                int maniPart = Math.max(20, (int) (Math.round((totalSrvDuration * 0.45) / 5.0) * 5));
                                srvDuration = Math.max(25, totalSrvDuration - maniPart);
                                comboPartTag = "[Combo: Pedicure]";
                            } else {
                                srvDuration = Math.max(15, totalSrvDuration / keysToSchedule.size());
                                comboPartTag = "[Combo Part " + (partIdx + 1) + "]";
                            }
                        }

                        // Resolve per-service (or per-combo-part) time slot if provided
                        LocalDateTime serviceApptTime = currentServiceStart;
                        if (timeSlots != null && !srvKey.isEmpty()) {
                            String customSlot = timeSlots.get(srvKey);
                            if (customSlot != null && !customSlot.isBlank()) {
                                try {
                                    if (customSlot.contains("T")) {
                                        serviceApptTime = LocalDateTime.parse(customSlot.trim());
                                    } else {
                                        LocalTime parsedTime = LocalTime.parse(customSlot.trim());
                                        serviceApptTime = bookingRequest.getAppointmentTime().toLocalDate().atTime(parsedTime);
                                    }
                                } catch (Exception ignored) {
                                }
                            }
                        }

                        // Check if per-service (or per-combo-part) staff selection was assigned.
                        // In a multi-guest booking, only inherit top-level resolvedTech for Guest 1 unless Guest 2 explicitly has no assignments.
                        UserEntity serviceSpecificTech = (i == 0 || !isGroupBooking) ? resolvedTech : null;
                        if (guest.getServiceStaffAssignments() != null && !srvKey.isEmpty()) {
                            if (guest.getServiceStaffAssignments().containsKey(srvKey)) {
                                Long assignedTechId = guest.getServiceStaffAssignments().get(srvKey);
                                if (assignedTechId != null && assignedTechId > 0) {
                                    serviceSpecificTech = userRepository.findByTenantIdAndId(tenantId, assignedTechId).orElse(null);
                                } else {
                                    serviceSpecificTech = null;
                                }
                            }
                        }

                        boolean bookedAsAnyoneAvailable = (serviceSpecificTech == null && !Boolean.TRUE.equals(bookingRequest.getManualOverride()));

                        String baseNotes = guest.getNotes() != null ? guest.getNotes().trim() : "";
                        String formattedNotes = baseNotes;
                        if (comboPartTag != null) {
                            formattedNotes = formattedNotes.isEmpty() ? comboPartTag : comboPartTag + " " + formattedNotes;
                        }
                        if (guestItems.size() > 1) {
                            String prefix = "[" + label + "]";
                            formattedNotes = formattedNotes.isEmpty() ? prefix : prefix + " " + formattedNotes;
                        }
                        if (bookedAsAnyoneAvailable && !formattedNotes.contains("[ANYONE AVAILABLE]")) {
                            formattedNotes = formattedNotes.isEmpty() ? "[ANYONE AVAILABLE]" : "[ANYONE AVAILABLE] " + formattedNotes;
                        }

                        PlannedBookingLine line = new PlannedBookingLine();
                        line.guestNumber = guestNum;
                        line.guest = guest;
                        line.guestCustomer = guestCustomer;
                        line.service = srv;
                        line.nailTech = serviceSpecificTech;
                        line.startTime = serviceApptTime;
                        line.endTime = serviceApptTime.plusMinutes(srvDuration);
                        line.durationMinutes = srvDuration;
                        line.bookedAsAnyoneAvailable = bookedAsAnyoneAvailable;
                        line.formattedNotes = formattedNotes;
                        guestPlannedLines.add(line);

                        currentServiceStart = line.endTime;
                    }
                }

                // Sort guest lines chronologically and ensure no two services for the same guest overlap each other
                List<PlannedBookingLine> chronologicalGuestLines = new ArrayList<>(guestPlannedLines);
                chronologicalGuestLines.sort(java.util.Comparator.comparing(l -> l.startTime));
                for (int a = 0; a < chronologicalGuestLines.size(); a++) {
                    for (int b = a + 1; b < chronologicalGuestLines.size(); b++) {
                        PlannedBookingLine la = chronologicalGuestLines.get(a);
                        PlannedBookingLine lb = chronologicalGuestLines.get(b);
                        if (la.startTime.isBefore(lb.endTime) && lb.startTime.isBefore(la.endTime)) {
                            return ResponseEntity.status(HttpStatus.CONFLICT)
                                    .body(Map.of("message", label + " has overlapping service times (" + la.service.getName() + " and " + lb.service.getName() + "). Please choose non-overlapping slots."));
                        }
                    }
                }

                // Group contiguous same-tech segments within this guest's visit into continuous validation blocks
                List<List<PlannedBookingLine>> contiguousTechBlocks = new ArrayList<>();
                for (PlannedBookingLine line : chronologicalGuestLines) {
                    if (!contiguousTechBlocks.isEmpty()) {
                        List<PlannedBookingLine> prevBlock = contiguousTechBlocks.get(contiguousTechBlocks.size() - 1);
                        PlannedBookingLine prevLast = prevBlock.get(prevBlock.size() - 1);
                        Long prevTid = prevLast.nailTech != null ? prevLast.nailTech.getId() : null;
                        Long curTid = line.nailTech != null ? line.nailTech.getId() : null;
                        boolean sameSpecific = (prevTid != null && prevTid.equals(curTid));
                        boolean sameAnyone = (prevTid == null && curTid == null && isGroupBooking);
                        if ((sameSpecific || sameAnyone) && prevLast.endTime.equals(line.startTime)) {
                            prevBlock.add(line);
                            continue;
                        }
                    }
                    List<PlannedBookingLine> newBlock = new ArrayList<>();
                    newBlock.add(line);
                    contiguousTechBlocks.add(newBlock);
                }

                LocalDateTime guestEarliestStart = chronologicalGuestLines.isEmpty() ? bookingRequest.getAppointmentTime() : chronologicalGuestLines.get(0).startTime;
                for (List<PlannedBookingLine> grp : contiguousTechBlocks) {
                    PlannedBookingLine firstL = grp.get(0);
                    PlannedBookingLine lastL = grp.get(grp.size() - 1);
                    boolean isImmediateContinuation = firstL.startTime.isAfter(guestEarliestStart)
                            && chronologicalGuestLines.stream().anyMatch(prev -> prev.endTime.equals(firstL.startTime));
                    PlannedValidationBlock vb = new PlannedValidationBlock();
                    vb.guestNumber = guestNum;
                    vb.lines = grp;
                    vb.blockStart = firstL.startTime;
                    vb.blockEnd = lastL.endTime;
                    vb.enforceIntake = !isImmediateContinuation;
                    vb.isSpecificTech = (firstL.nailTech != null && firstL.nailTech.getId() != null);
                    allValidationBlocks.add(vb);
                }

                allPlannedLines.addAll(guestPlannedLines);
                grandTotal = grandTotal.add(guestSubtotal);
                totalDurationMinutes += guestDuration;

                Map<String, Object> guestSummary = new LinkedHashMap<>();
                guestSummary.put("guestNumber", guestNum);
                guestSummary.put("customerName", guest.getCustomerName().trim());
                guestSummary.put("customerPhone", guest.getCustomerPhone().trim());
                guestSummary.put("customerEmail", guest.getCustomerEmail() != null ? guest.getCustomerEmail().trim() : "");
                guestSummary.put("notes", guest.getNotes() != null ? guest.getNotes().trim() : "");
                guestSummary.put("services", guestServices);
                guestSummary.put("subtotal", guestSubtotal);
                guestSummary.put("durationMinutes", guestDuration);
                guestReceipts.add(guestSummary);
            }

            // Phase 1B: Atomic Cross-Guest & Parallel Technician Validation (specific technicians reserved FIRST,
            // then Anyone Available guests matched to distinct remaining free technicians)
            if (!Boolean.TRUE.equals(bookingRequest.getManualOverride())) {
                List<PlannedValidationBlock> orderedBlocks = new ArrayList<>(allValidationBlocks);
                // Specific tech blocks first; then longest Anyone Available blocks first
                orderedBlocks.sort((a, b) -> {
                    if (a.isSpecificTech != b.isSpecificTech) return a.isSpecificTech ? -1 : 1;
                    long durA = java.time.Duration.between(a.blockStart, a.blockEnd).toMinutes();
                    long durB = java.time.Duration.between(b.blockStart, b.blockEnd).toMinutes();
                    return Long.compare(durB, durA);
                });

                for (PlannedValidationBlock vb : orderedBlocks) {
                    PlannedBookingLine firstLine = vb.lines.get(0);
                    UserEntity virtualCapacityTech = null;
                    if (vb.isSpecificTech) {
                        UserEntity blockTech = firstLine.nailTech;
                        Long checkTechId = blockTech.getId();
                        String tName = (blockTech.getName() != null && !blockTech.getName().isBlank()) ? blockTech.getName() : "Selected specialist";

                        if (staffDayOffRepository != null && staffDayOffRepository.existsByTenantIdAndStaffIdAndOffDate(tenantId, checkTechId, vb.blockStart.toLocalDate())) {
                            return ResponseEntity.badRequest().body(Map.of("message", tName + " is off on this date. Please choose another specialist or Anyone Available."));
                        }
                        if (!isWithinTechShift(blockTech, vb.blockStart, vb.blockEnd, closingGraceMins, lastIntakeBeforeCloseMins, vb.enforceIntake)) {
                            return ResponseEntity.badRequest().body(Map.of("message", tName + " works " + formatShiftRange(blockTech) + ". Please choose a time inside their shift or Anyone Available."));
                        }
                        boolean hasConf = isTechBusyAtWindow(checkTechId, vb.blockStart, vb.blockEnd, 15, dayAppts, simulatedBatchAppts);
                        if (hasConf) {
                            return ResponseEntity.status(HttpStatus.CONFLICT)
                                    .body(Map.of("message", tName + " is already booked or assigned to another guest at " + formatTime12Hour(vb.blockStart) + ". Please choose another time or specialist."));
                        }
                        virtualCapacityTech = blockTech;
                    } else if (!tenantTechs.isEmpty()) {
                        // Anyone Available mode: verify capacity exists (accounting for assigned + unassigned queue bookings)
                        // while keeping nailTech = null so the booking stays unassigned in the front-desk queue.
                        List<UserEntity> freeTechsForWindow = new ArrayList<>();
                        for (UserEntity tech : tenantTechs) {
                            if (tech.getId() == null) continue;
                            if (staffDayOffRepository != null && staffDayOffRepository.existsByTenantIdAndStaffIdAndOffDate(tenantId, tech.getId(), vb.blockStart.toLocalDate())) {
                                continue;
                            }
                            if (!isWithinTechShift(tech, vb.blockStart, vb.blockEnd, closingGraceMins, lastIntakeBeforeCloseMins, vb.enforceIntake)) {
                                continue;
                            }
                            boolean busy = isTechBusyAtWindow(tech.getId(), vb.blockStart, vb.blockEnd, 15, dayAppts, simulatedBatchAppts);
                            if (!busy) {
                                freeTechsForWindow.add(tech);
                            }
                        }
                        int unassignedOverlap = countOverlappingUnassignedAppointments(vb.blockStart, vb.blockEnd, 15, dayAppts, null);
                        if (freeTechsForWindow.size() <= unassignedOverlap) {
                            return ResponseEntity.status(HttpStatus.CONFLICT)
                                    .body(Map.of("message", isGroupBooking
                                            ? ("Not enough distinct specialists are available simultaneously at " + formatTime12Hour(vb.blockStart) + " for all " + guestItems.size() + " guests. Please choose another time.")
                                            : ("All specialists are booked for " + firstLine.service.getName() + " at " + formatTime12Hour(vb.blockStart) + ". Please choose another time.")));
                        }
                        // Claim one virtual tech in simulatedBatchAppts for remaining guests in this group,
                        // but keep bl.nailTech = null so the persisted appointment remains unassigned!
                        virtualCapacityTech = freeTechsForWindow.get(0);
                    }

                    // Claim this technician's window in simulatedBatchAppts so no other guest in this group can reuse them
                    for (PlannedBookingLine bl : vb.lines) {
                        Appointment sim = new Appointment();
                        sim.setAppointmentTime(bl.startTime);
                        sim.setNailTech(virtualCapacityTech != null ? virtualCapacityTech : bl.nailTech);
                        ServiceEntity durSrv = new ServiceEntity();
                        durSrv.setDurationMinutes(bl.durationMinutes);
                        sim.setService(durSrv);
                        sim.setStatus(Appointment.AppointmentStatus.PENDING);
                        simulatedBatchAppts.add(sim);
                    }
                }
            }

            // Phase 2: All validations passed — persist every service line item with its exact startTime, staffId, and shared groupBookingId
            for (PlannedBookingLine line : allPlannedLines) {
                Appointment appt = new Appointment();
                appt.setTenantId(tenantId);
                appt.setCustomerName(line.guest.getCustomerName().trim());
                appt.setCustomerEmail(line.guest.getCustomerEmail() != null ? line.guest.getCustomerEmail().trim() : "");
                appt.setCustomerPhone(line.guest.getCustomerPhone().trim());
                appt.setAppointmentTime(line.startTime);
                appt.setStationPreference(bookingRequest.getStationPreference());
                appt.setCancellationToken(UUID.randomUUID().toString());
                if (isGroupBooking) {
                    appt.setGroupBookingId(sharedGroupBookingId);
                    appt.setGroupGuestIndex(line.guestNumber);
                    appt.setGroupGuestCount(guestItems.size());
                }
                if (line.guestCustomer != null) {
                    if (line.guestCustomer.getMedicalFlags() != null && !line.guestCustomer.getMedicalFlags().isBlank()) {
                        appt.setMedicalFlags(line.guestCustomer.getMedicalFlags());
                    }
                    if (line.guestCustomer.getColorFormula() != null && !line.guestCustomer.getColorFormula().isBlank()) {
                        appt.setColorFormula(line.guestCustomer.getColorFormula());
                    }
                }
                appt.setNailTech(line.nailTech);
                appt.setService(line.service);
                appt.setNotes(line.formattedNotes);

                Appointment saved = appointmentRepository.save(appt);
                savedAppointments.add(saved);

                Map<String, Object> lineItemMap = new LinkedHashMap<>();
                lineItemMap.put("appointmentId", saved.getId());
                lineItemMap.put("guestNumber", line.guestNumber);
                if (isGroupBooking) {
                    lineItemMap.put("groupBookingId", sharedGroupBookingId);
                    lineItemMap.put("groupGuestIndex", line.guestNumber);
                    lineItemMap.put("groupGuestCount", guestItems.size());
                }
                lineItemMap.put("serviceId", line.service != null ? line.service.getId() : null);
                lineItemMap.put("serviceName", line.service != null ? line.service.getName() : null);
                lineItemMap.put("staffId", line.nailTech != null ? line.nailTech.getId() : null);
                lineItemMap.put("staffName", line.nailTech != null ? (line.nailTech.getName() != null ? line.nailTech.getName() : line.nailTech.getUsername()) : "Anyone Available");
                lineItemMap.put("startTime", line.startTime.toString());
                lineItemMap.put("endTime", line.endTime.toString());
                lineItemMap.put("durationMinutes", line.durationMinutes);
                responseLineItems.add(lineItemMap);

                if (auditService != null) {
                    String performedBy = Boolean.TRUE.equals(bookingRequest.getManualOverride())
                            ? auditService.resolvePerformedBy("ADMIN")
                            : auditService.resolvePerformedBy("CUSTOMER");
                    auditService.logActivity(
                            tenantId,
                            line.guestCustomer != null ? line.guestCustomer.getId() : null,
                            saved.getId(),
                            saved.getCustomerName(),
                            saved.getCustomerEmail(),
                            saved.getCustomerPhone(),
                            "BOOKED",
                            performedBy,
                            saved.getNotes()
                    );
                }
            }

            LocalDateTime earliestStartTime = allPlannedLines.stream()
                    .map(l -> l.startTime)
                    .min(LocalDateTime::compareTo)
                    .orElse(bookingRequest.getAppointmentTime());
            LocalDateTime latestEndTime = allPlannedLines.stream()
                    .map(l -> l.endTime)
                    .max(LocalDateTime::compareTo)
                    .orElse(bookingRequest.getAppointmentTime().plusMinutes(Math.max(15, totalDurationMinutes)));
            Map<String, Object> responseBody = new LinkedHashMap<>();
            Appointment primary = savedAppointments.isEmpty() ? null : savedAppointments.get(0);
            responseBody.put("id", primary != null ? primary.getId() : null);
            responseBody.put("cancellationToken", primary != null ? primary.getCancellationToken() : null);
            responseBody.put("tenantId", tenantId);
            if (isGroupBooking) {
                responseBody.put("groupBookingId", sharedGroupBookingId);
                responseBody.put("bookingGroupReference", sharedGroupBookingId);
                responseBody.put("guestCount", guestItems.size());
            }
            responseBody.put("appointmentTime", earliestStartTime);
            responseBody.put("estimatedEndTime", latestEndTime.toString());
            responseBody.put("stationPreference", bookingRequest.getStationPreference());
            responseBody.put("nailTech", resolvedTech);
            responseBody.put("guests", guestReceipts);
            responseBody.put("grandTotal", grandTotal);
            responseBody.put("totalDurationMinutes", totalDurationMinutes);
            responseBody.put("lineItems", responseLineItems);
            responseBody.put("appointments", savedAppointments);

            if (notificationService != null) {
                try {
                    notificationService.sendMultiGuestBookingConfirmations(
                            savedAppointments,
                            guestReceipts,
                            tenantId,
                            grandTotal
                    );
                } catch (Exception ignored) {
                }
            }

            return ResponseEntity.ok(responseBody);
        }

        // Branch 2: Standard single-service booking (backward compatible)
        if (bookingRequest.getCustomerName() == null || bookingRequest.getCustomerName().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "Customer name is required."));
        }
        if (bookingRequest.getCustomerEmail() != null && !bookingRequest.getCustomerEmail().isBlank() && !isValidEmail(bookingRequest.getCustomerEmail())) {
            return ResponseEntity.badRequest().body(Map.of("message", "Please enter a valid email address (e.g. name@example.com)."));
        }
        if (bookingRequest.getCustomerPhone() == null || bookingRequest.getCustomerPhone().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "Customer phone number is required."));
        }

        Long singleServiceId = null;
        if (bookingRequest.getService() != null && bookingRequest.getService().getId() != null) {
            singleServiceId = bookingRequest.getService().getId();
        } else if (bookingRequest.getServiceIds() != null && !bookingRequest.getServiceIds().isEmpty()) {
            singleServiceId = bookingRequest.getServiceIds().get(0);
        }

        if (singleServiceId == null) {
            return ResponseEntity.badRequest().body(Map.of("message", "Please select a service."));
        }

        Optional<ServiceEntity> tenantService = serviceRepository.findByTenantIdAndId(tenantId, singleServiceId);
        if (tenantService.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("message", "Selected service does not belong to this salon."));
        }

        LocalDateTime singleApptTime = bookingRequest.getAppointmentTime();
        if (bookingRequest.getServiceTimeSlots() != null && singleServiceId != null) {
            String customSlot = bookingRequest.getServiceTimeSlots().get(String.valueOf(singleServiceId));
            if (customSlot != null && !customSlot.isBlank()) {
                try {
                    if (customSlot.contains("T")) {
                        singleApptTime = LocalDateTime.parse(customSlot.trim());
                    } else {
                        LocalTime parsedTime = LocalTime.parse(customSlot.trim());
                        singleApptTime = bookingRequest.getAppointmentTime().toLocalDate().atTime(parsedTime);
                    }
                } catch (Exception ignored) {
                }
            }
        }

        int estDuration = (tenantService.get().getDurationMinutes() != null && tenantService.get().getDurationMinutes() > 0)
                ? tenantService.get().getDurationMinutes() : 45;
        LocalDateTime singleSlotEnd = singleApptTime.plusMinutes(estDuration);

        boolean singleBookedAsAnyoneAvailable = (resolvedTech == null && !Boolean.TRUE.equals(bookingRequest.getManualOverride()));
        if (!Boolean.TRUE.equals(bookingRequest.getManualOverride())) {
            if (resolvedTech == null && !tenantTechs.isEmpty()) {
                List<Appointment> dayAppts = appointmentRepository.findByTenantIdAndAppointmentTimeBetween(
                        tenantId,
                        singleApptTime.toLocalDate().atStartOfDay(),
                        singleApptTime.toLocalDate().plusDays(1).atStartOfDay()
                );
                int freeTechCount = 0;
                for (UserEntity tech : tenantTechs) {
                    if (tech.getId() == null) continue;
                    if (staffDayOffRepository != null && staffDayOffRepository.existsByTenantIdAndStaffIdAndOffDate(tenantId, tech.getId(), singleApptTime.toLocalDate())) {
                        continue;
                    }
                    boolean busy = isTechBusyAtWindow(tech.getId(), singleApptTime, singleSlotEnd, 15, dayAppts, null);
                    if (!busy) {
                        freeTechCount++;
                    }
                }
                int unassignedOverlap = countOverlappingUnassignedAppointments(singleApptTime, singleSlotEnd, 15, dayAppts, null);
                if (freeTechCount <= unassignedOverlap) {
                    return ResponseEntity.status(HttpStatus.CONFLICT)
                            .body(Map.of("message", "All specialists are booked at the selected time slot. Please choose another time or specialist."));
                }
                // Keep resolvedTech = null so "Anyone Available" stays unassigned in the front-desk queue
            }
        }

        Customer customer = syncCustomerRecord(
                bookingRequest.getCustomerName(),
                bookingRequest.getCustomerEmail(),
                bookingRequest.getCustomerPhone(),
                tenantId
        );

        Appointment appointment = new Appointment();
        appointment.setTenantId(tenantId);
        appointment.setCustomerName(bookingRequest.getCustomerName().trim());
        appointment.setCustomerEmail(bookingRequest.getCustomerEmail() != null ? bookingRequest.getCustomerEmail().trim() : "");
        appointment.setCustomerPhone(bookingRequest.getCustomerPhone().trim());
        appointment.setAppointmentTime(singleApptTime);
        String singleNotes = bookingRequest.getNotes() != null ? bookingRequest.getNotes().trim() : "";
        if (singleBookedAsAnyoneAvailable && !singleNotes.contains("[ANYONE AVAILABLE]")) {
            singleNotes = singleNotes.isEmpty() ? "[ANYONE AVAILABLE]" : "[ANYONE AVAILABLE] " + singleNotes;
        }
        appointment.setNotes(singleNotes.isEmpty() ? bookingRequest.getNotes() : singleNotes);
        appointment.setStationPreference(bookingRequest.getStationPreference());
        appointment.setCancellationToken(UUID.randomUUID().toString());
        if (customer != null) {
            if (customer.getMedicalFlags() != null && !customer.getMedicalFlags().isBlank()) {
                appointment.setMedicalFlags(customer.getMedicalFlags());
            }
            if (customer.getColorFormula() != null && !customer.getColorFormula().isBlank()) {
                appointment.setColorFormula(customer.getColorFormula());
            }
        }
        appointment.setService(tenantService.get());
        appointment.setNailTech(resolvedTech);

        Appointment saved = appointmentRepository.save(appointment);

        if (auditService != null) {
            String performedBy = Boolean.TRUE.equals(bookingRequest.getManualOverride())
                    ? auditService.resolvePerformedBy("ADMIN")
                    : auditService.resolvePerformedBy("CUSTOMER");
            auditService.logActivity(
                    tenantId,
                    customer != null ? customer.getId() : null,
                    saved.getId(),
                    saved.getCustomerName(),
                    saved.getCustomerEmail(),
                    saved.getCustomerPhone(),
                    "BOOKED",
                    performedBy,
                    saved.getNotes()
            );
        }

        if (notificationService != null) {
            try {
                notificationService.sendBookingConfirmation(saved);
            } catch (Exception ignored) {
            }
        }

        return ResponseEntity.ok(saved);
    }

    private List<Long> extractGuestServiceIds(BookingRequestDto.GuestBookingItem guest) {
        List<Long> ids = new ArrayList<>();
        if (guest.getServiceIds() != null) {
            for (Long id : guest.getServiceIds()) {
                if (id != null && !ids.contains(id)) {
                    ids.add(id);
                }
            }
        }
        if (guest.getServices() != null) {
            for (ServiceEntity s : guest.getServices()) {
                if (s != null && s.getId() != null && !ids.contains(s.getId())) {
                    ids.add(s.getId());
                }
            }
        }
        return ids;
    }

    private Customer syncCustomerRecord(String name, String email, String phone) {
        return syncCustomerRecord(name, email, phone, "default");
    }

    private Customer syncCustomerRecord(String name, String email, String phone, String tenantId) {
        if (email == null || email.isBlank()) {
            return null;
        }
        String cleanTenant = (tenantId != null && !tenantId.isBlank()) ? tenantId.trim().toLowerCase() : "default";
        try {
            Customer customer = customerRepository.findByTenantIdAndEmail(cleanTenant, email.trim())
                    .orElseGet(Customer::new);
            customer.setName(name != null ? name.trim() : "");
            customer.setEmail(email.trim());
            customer.setPhone(phone != null ? phone.trim() : "");
            customer.setTenantId(cleanTenant);
            return customerRepository.save(customer);
        } catch (Exception ignored) {
            return null;
        }
    }

    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN', 'ADMIN', 'ROLE_STAFF', 'STAFF', 'ROLE_NAIL_TECH')")
    @Transactional
    @PatchMapping("/{id}/status")
    public ResponseEntity<?> updateAppointmentStatus(
            @PathVariable Long id,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String reason,
            @RequestParam(required = false) String notes,
            @RequestParam(required = false) String colorFormula,
            @RequestParam(required = false) String medicalFlags,
            @RequestParam(required = false, defaultValue = "true") Boolean notifyCustomer,
            @RequestBody(required = false) Map<String, Object> body,
            HttpServletRequest request
    ) {
        String effectiveStatus = status;
        String effectiveReason = reason != null ? reason : notes;
        String effectiveColor = colorFormula;
        String effectiveFlags = medicalFlags;
        boolean shouldNotify = (notifyCustomer != null) ? notifyCustomer : true;
        if (body != null) {
            if (effectiveStatus == null && body.containsKey("status")) {
                effectiveStatus = String.valueOf(body.get("status"));
            }
            if (effectiveReason == null) {
                if (body.containsKey("reason")) effectiveReason = String.valueOf(body.get("reason"));
                else if (body.containsKey("notes")) effectiveReason = String.valueOf(body.get("notes"));
            }
            if (effectiveColor == null && body.containsKey("colorFormula")) {
                effectiveColor = String.valueOf(body.get("colorFormula"));
            }
            if (effectiveFlags == null && body.containsKey("medicalFlags")) {
                effectiveFlags = String.valueOf(body.get("medicalFlags"));
            }
            if (body.containsKey("notifyCustomer")) {
                shouldNotify = Boolean.parseBoolean(String.valueOf(body.get("notifyCustomer")));
            }
        }
        if (effectiveStatus == null || effectiveStatus.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "Status parameter is required."));
        }

        String tenantId = tenantContextResolver.resolveTenantId(request);
        final String finalStatus = effectiveStatus.trim();
        final String finalReason = effectiveReason != null ? effectiveReason.trim() : null;
        final String finalColor = (effectiveColor != null && !effectiveColor.isBlank()) ? effectiveColor.trim() : null;
        final String finalFlags = (effectiveFlags != null && !effectiveFlags.isBlank()) ? effectiveFlags.trim() : null;
        final boolean finalShouldNotify = shouldNotify;

        Optional<Appointment> apptOpt = appointmentRepository.findByTenantIdAndId(tenantId, id);
        if (apptOpt.isEmpty()) {
            apptOpt = appointmentRepository.findById(id);
        }

        if (apptOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("message", "Appointment not found for ID: " + id));
        }

        Appointment appointment = apptOpt.get();
        try {
            Appointment.AppointmentStatus newStatus = Appointment.AppointmentStatus.valueOf(finalStatus.toUpperCase());
            appointment.setStatus(newStatus);

            if (finalColor != null) {
                appointment.setColorFormula(finalColor);
            }
            if (finalFlags != null) {
                appointment.setMedicalFlags(finalFlags);
            }

            // Look up customer record to link customer_id & sync color/safety profile
            Customer customer = null;
            if (appointment.getCustomerEmail() != null && !appointment.getCustomerEmail().isBlank()) {
                customer = customerRepository.findByTenantIdAndEmail(appointment.getTenantId(), appointment.getCustomerEmail().trim()).orElse(null);
                if (customer != null) {
                    boolean customerUpdated = false;
                    if (finalColor != null) {
                        customer.setColorFormula(finalColor);
                        customerUpdated = true;
                    }
                    if (finalFlags != null) {
                        customer.setMedicalFlags(finalFlags);
                        customerUpdated = true;
                    }
                    if (customerUpdated) {
                        customerRepository.save(customer);
                    }
                }
            }

            String serviceName = (appointment.getService() != null && appointment.getService().getName() != null)
                    ? appointment.getService().getName() : "Nail Service";
            String staffName = (appointment.getNailTech() != null)
                    ? (appointment.getNailTech().getName() != null ? appointment.getNailTech().getName() : appointment.getNailTech().getUsername())
                    : "Anyone Available";

            String auditDescription;

            if (newStatus == Appointment.AppointmentStatus.CONFIRMED) {
                auditDescription = "Customer arrived & confirmed for " + serviceName + " with " + staffName +
                        (finalReason != null && !finalReason.isBlank() ? " | " + finalReason : "");
            } else if (newStatus == Appointment.AppointmentStatus.CANCELLED) {
                String why = (finalReason != null && !finalReason.isBlank()) ? finalReason : "Cancelled by salon administrator";
                auditDescription = "Cancelled: " + why;
            } else if (newStatus == Appointment.AppointmentStatus.NO_SHOW) {
                String why = (finalReason != null && !finalReason.isBlank()) ? finalReason : "Customer did not show up (Marked by admin)";
                auditDescription = "Marked NO_SHOW: " + why;
            } else if (newStatus == Appointment.AppointmentStatus.COMPLETED) {
                auditDescription = "Service completed: " + serviceName + " with " + staffName +
                        (finalReason != null && !finalReason.isBlank() ? " | " + finalReason : "") +
                        (finalColor != null ? " | Formula: " + finalColor : "");
            } else {
                auditDescription = "Status changed to " + newStatus.name() +
                        (finalReason != null && !finalReason.isBlank() ? " (" + finalReason + ")" : "");
            }

            Appointment updated = appointmentRepository.save(appointment);

            if (newStatus == Appointment.AppointmentStatus.COMPLETED && transactionRepository != null && body != null) {
                try {
                    java.math.BigDecimal subtotal = body.containsKey("subtotal") ? new java.math.BigDecimal(String.valueOf(body.get("subtotal"))) :
                            (appointment.getService() != null && appointment.getService().getPrice() != null ? appointment.getService().getPrice() : java.math.BigDecimal.ZERO);
                    java.math.BigDecimal taxRate = body.containsKey("taxRate") ? new java.math.BigDecimal(String.valueOf(body.get("taxRate"))) : new java.math.BigDecimal("0.0825");
                    java.math.BigDecimal taxAmount = body.containsKey("taxAmount") ? new java.math.BigDecimal(String.valueOf(body.get("taxAmount"))) : subtotal.multiply(taxRate).setScale(2, java.math.RoundingMode.HALF_UP);
                    java.math.BigDecimal tipAmount = body.containsKey("tipAmount") ? new java.math.BigDecimal(String.valueOf(body.get("tipAmount"))) : java.math.BigDecimal.ZERO;
                    java.math.BigDecimal discount = body.containsKey("discountAmount") ? new java.math.BigDecimal(String.valueOf(body.get("discountAmount"))) : java.math.BigDecimal.ZERO;
                    java.math.BigDecimal totalAmount = body.containsKey("totalAmount") ? new java.math.BigDecimal(String.valueOf(body.get("totalAmount"))) : subtotal.add(taxAmount).add(tipAmount).subtract(discount);
                    String payMethod = body.containsKey("paymentMethod") ? String.valueOf(body.get("paymentMethod")).toUpperCase() : "CARD";
                    String splitDetails = body.containsKey("splitDetails") ? String.valueOf(body.get("splitDetails")) : null;

                    com.example.demo.entity.AppointmentTransaction tx = new com.example.demo.entity.AppointmentTransaction();
                    tx.setTenantId(tenantId);
                    tx.setAppointmentId(updated.getId());
                    tx.setCustomerId(customer != null ? customer.getId() : null);
                    tx.setNailTechId(appointment.getNailTech() != null ? appointment.getNailTech().getId() : null);
                    tx.setNailTechName(staffName);
                    tx.setCustomerName(updated.getCustomerName());
                    tx.setSubtotal(subtotal);
                    tx.setTaxRate(taxRate);
                    tx.setTaxAmount(taxAmount);
                    tx.setTipAmount(tipAmount);
                    tx.setDiscountAmount(discount);
                    tx.setTotalAmount(totalAmount);
                    tx.setPaymentMethod(payMethod);
                    tx.setSplitDetails(splitDetails);
                    tx.setNotes(finalReason);
                    tx.setStatus("COMPLETED");
                    tx.setCreatedAt(java.time.LocalDateTime.now());
                    transactionRepository.save(tx);
                } catch (Exception ignored) {
                }
            }

            if (auditService != null) {
                String performedBy = auditService.resolvePerformedBy("ADMIN");
                auditService.logActivity(
                        updated.getTenantId(),
                        customer != null ? customer.getId() : null,
                        updated.getId(),
                        updated.getCustomerName(),
                        updated.getCustomerEmail(),
                        updated.getCustomerPhone(),
                        newStatus.name(),
                        performedBy,
                        auditDescription
                );
            }

            if (finalShouldNotify && notificationService != null) {
                try {
                    if (newStatus == Appointment.AppointmentStatus.CANCELLED) {
                        notificationService.sendCancellationNotice(updated, finalReason);
                    }
                } catch (Exception ignored) {
                }
            }

            return ResponseEntity.ok(Map.of(
                    "message", "Appointment status updated successfully to " + newStatus.name(),
                    "status", newStatus.name(),
                    "appointment", updated
            ));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("message", "Invalid status value provided: " + finalStatus));
        }
    }

    /**
     * Admin freely updates the appointment notes without changing status.
     */
    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN', 'ADMIN', 'ROLE_STAFF', 'STAFF', 'ROLE_NAIL_TECH')")
    @Transactional
    @PatchMapping("/{id}/notes")
    public ResponseEntity<?> updateAppointmentNotes(
            @PathVariable Long id,
            @RequestBody(required = false) Map<String, Object> body,
            @RequestParam(required = false) String notes,
            HttpServletRequest request
    ) {
        String tenantId = tenantContextResolver.resolveTenantId(request);
        Optional<Appointment> apptOpt = appointmentRepository.findByTenantIdAndId(tenantId, id);
        if (apptOpt.isEmpty()) {
            apptOpt = appointmentRepository.findById(id);
        }
        if (apptOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("message", "Appointment not found for ID: " + id));
        }

        Appointment appointment = apptOpt.get();
        String effectiveNotes = notes;
        if (body != null && body.containsKey("notes")) {
            effectiveNotes = String.valueOf(body.get("notes"));
        }
        appointment.setNotes(effectiveNotes != null ? effectiveNotes.trim() : "");
        Appointment saved = appointmentRepository.save(appointment);

        if (auditService != null) {
            Customer customer = null;
            if (saved.getCustomerEmail() != null && !saved.getCustomerEmail().isBlank()) {
                customer = customerRepository.findByTenantIdAndEmail(saved.getTenantId(), saved.getCustomerEmail().trim()).orElse(null);
            }
            String performedBy = auditService.resolvePerformedBy("ADMIN");
            auditService.logActivity(
                    saved.getTenantId(),
                    customer != null ? customer.getId() : null,
                    saved.getId(),
                    saved.getCustomerName(),
                    saved.getCustomerEmail(),
                    saved.getCustomerPhone(),
                    "NOTE_UPDATED",
                    performedBy,
                    "Admin edited notes: " + (saved.getNotes().isEmpty() ? "[Cleared]" : saved.getNotes())
            );
        }

        return ResponseEntity.ok(Map.of(
                "message", "Notes updated successfully",
                "appointment", saved
        ));
    }

    /**
     * Sends a reminder notification to a specific appointment customer.
     */
    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN', 'ADMIN', 'ROLE_STAFF', 'STAFF', 'ROLE_NAIL_TECH')")
    @PostMapping("/{id}/remind")
    public ResponseEntity<?> sendSingleReminder(
            @PathVariable Long id,
            HttpServletRequest request
    ) {
        String tenantId = tenantContextResolver.resolveTenantId(request);
        Optional<Appointment> apptOpt = appointmentRepository.findByTenantIdAndId(tenantId, id);
        if (apptOpt.isEmpty()) {
            apptOpt = appointmentRepository.findById(id);
        }
        if (apptOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("message", "Appointment not found for ID: " + id));
        }

        Appointment appointment = apptOpt.get();
        String performedBy = (auditService != null) ? auditService.resolvePerformedBy("ADMIN") : "ADMIN";
        if (reminderService != null) {
            Map<String, Object> result = reminderService.sendSingleAppointmentReminder(appointment, performedBy);
            return ResponseEntity.ok(result);
        } else if (notificationService != null) {
            notificationService.sendAppointmentReminder(appointment);
            appointment.setReminderSentAt(LocalDateTime.now());
            appointmentRepository.save(appointment);
            return ResponseEntity.ok(Map.of(
                    "success", true,
                    "message", "Reminder sent successfully to " + appointment.getCustomerName(),
                    "reminderSentAt", appointment.getReminderSentAt()
            ));
        }
        return ResponseEntity.ok(Map.of("success", false, "message", "Notification service unavailable"));
    }

    @GetMapping("/by-token/{token}")
    public ResponseEntity<?> getAppointmentByToken(@PathVariable String token) {
        if (token == null || token.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "Token is required"));
        }
        return appointmentRepository.findByCancellationToken(token.trim())
                .map(appt -> {
                    Map<String, Object> details = new LinkedHashMap<>();
                    details.put("id", appt.getId());
                    details.put("tenantId", appt.getTenantId());
                    details.put("customerName", appt.getCustomerName());
                    details.put("customerEmail", appt.getCustomerEmail());
                    details.put("customerPhone", appt.getCustomerPhone());
                    details.put("appointmentTime", appt.getAppointmentTime());
                    details.put("service", appt.getService());
                    details.put("serviceName", appt.getService() != null ? appt.getService().getName() : "Service");
                    details.put("nailTech", appt.getNailTech());
                    details.put("stationPreference", appt.getStationPreference());
                    details.put("status", appt.getStatus());
                    details.put("notes", appt.getNotes());
                    details.put("cancellationToken", appt.getCancellationToken());

                    if (notificationService != null) {
                        TenantConfig config = notificationService.resolveTenantConfig(appt.getTenantId());
                        if (config != null) {
                            details.put("salonName", config.getSalonName());
                            details.put("primaryColor", config.getPrimaryColor());
                            details.put("salonAddress", notificationService.resolveSalonAddress(config.getTenantKey()));
                            details.put("supportPhone", notificationService.resolveSupportPhone(config.getTenantKey()));
                        }
                    }

                    return ResponseEntity.ok(details);
                })
                .orElse(ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("message", "Appointment not found for provided token")));
    }

    @Transactional
    @PostMapping("/by-token/{token}/cancel")
    public ResponseEntity<?> cancelAppointmentByToken(
            @PathVariable String token,
            @RequestParam(required = false) String reason,
            @RequestBody(required = false) Map<String, Object> body
    ) {
        if (token == null || token.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "Token is required"));
        }
        String effectiveReason = reason;
        if (body != null && effectiveReason == null && body.containsKey("reason")) {
            effectiveReason = String.valueOf(body.get("reason"));
        }

        final String finalReason = effectiveReason != null ? effectiveReason.trim() : "Cancelled by customer via self-service portal";

        return appointmentRepository.findByCancellationToken(token.trim())
                .map(appt -> {
                    appt.setStatus(Appointment.AppointmentStatus.CANCELLED);
                    Appointment updated = appointmentRepository.save(appt);

                    if (auditService != null) {
                        Customer customer = null;
                        if (appt.getCustomerEmail() != null && !appt.getCustomerEmail().isBlank()) {
                            customer = customerRepository.findByTenantIdAndEmail(appt.getTenantId(), appt.getCustomerEmail().trim()).orElse(null);
                        }
                        auditService.logActivity(
                                appt.getTenantId(),
                                customer != null ? customer.getId() : null,
                                updated.getId(),
                                updated.getCustomerName(),
                                updated.getCustomerEmail(),
                                updated.getCustomerPhone(),
                                "CANCELLED",
                                "CUSTOMER",
                                finalReason
                        );
                    }

                    if (notificationService != null) {
                        try {
                            notificationService.sendCancellationNotice(updated, finalReason);
                        } catch (Exception ignored) {
                        }
                    }

                    return ResponseEntity.ok(Map.of(
                            "message", "Appointment cancelled successfully",
                            "status", "CANCELLED",
                            "appointment", updated
                    ));
                })
                .orElse(ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("message", "Appointment not found for provided token")));
    }

    @Transactional
    @PostMapping("/by-token/{token}/reschedule")
    public ResponseEntity<?> rescheduleAppointmentByToken(
            @PathVariable String token,
            @RequestBody Map<String, Object> body
    ) {
        if (token == null || token.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "Token is required"));
        }
        if (body == null || (!body.containsKey("appointmentTime") && !body.containsKey("date"))) {
            return ResponseEntity.badRequest().body(Map.of("message", "New appointment date/time is required."));
        }

        Optional<Appointment> existingOpt = appointmentRepository.findByCancellationToken(token.trim());
        if (existingOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("message", "Appointment not found for provided token"));
        }

        Appointment appt = existingOpt.get();
        if (appt.getStatus() == Appointment.AppointmentStatus.CANCELLED) {
            return ResponseEntity.badRequest().body(Map.of("message", "Cancelled appointments cannot be rescheduled. Please book a new appointment."));
        }
        if (appt.getStatus() == Appointment.AppointmentStatus.COMPLETED) {
            return ResponseEntity.badRequest().body(Map.of("message", "Completed appointments cannot be rescheduled."));
        }

        LocalDateTime newTime;
        try {
            if (body.containsKey("appointmentTime") && body.get("appointmentTime") != null && !String.valueOf(body.get("appointmentTime")).isBlank()) {
                newTime = LocalDateTime.parse(String.valueOf(body.get("appointmentTime")));
            } else {
                String dateStr = String.valueOf(body.get("date")).trim();
                String timeStr = String.valueOf(body.get("startTime") != null ? body.get("startTime") : body.get("time")).trim();
                if (!timeStr.contains(":")) {
                    timeStr = timeStr + ":00";
                }
                if (timeStr.length() == 5) {
                    timeStr = timeStr + ":00";
                }
                newTime = LocalDateTime.parse(dateStr + "T" + timeStr);
            }
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("message", "Invalid date/time format. Please select an available slot."));
        }

        // Sunday validation
        if (newTime.getDayOfWeek() == java.time.DayOfWeek.SUNDAY) {
            return ResponseEntity.badRequest().body(Map.of("message", "We are closed on Sundays. Please choose Monday through Saturday."));
        }

        // Past-time check: must be at least 15 minutes in the future
        LocalDateTime now = LocalDateTime.now();
        if (newTime.isBefore(now.plusMinutes(15))) {
            return ResponseEntity.badRequest().body(Map.of("message", "Appointment time must be at least 15 minutes in the future."));
        }

        // Business hours check (10:00 to 19:00)
        int hour = newTime.getHour();
        if (hour < 10 || hour > 19 || (hour == 19 && newTime.getMinute() > 0)) {
            return ResponseEntity.badRequest().body(Map.of("message", "Appointment time must be between 10:00 AM and 7:00 PM."));
        }

        // Conflict check for assigned technician
        if (appt.getNailTech() != null && appt.getNailTech().getId() != null) {
            int duration = (appt.getService() != null && appt.getService().getDurationMinutes() != null)
                    ? appt.getService().getDurationMinutes() : 45;
            LocalDateTime newSlotEnd = newTime.plusMinutes(duration);

            List<Appointment> dayAppts = appointmentRepository.findByTenantIdAndAppointmentTimeBetween(
                    appt.getTenantId(),
                    newTime.toLocalDate().atStartOfDay(),
                    newTime.toLocalDate().plusDays(1).atStartOfDay()
            );

            boolean conflict = dayAppts.stream()
                    .filter(a -> !a.getId().equals(appt.getId()))
                    .filter(a -> a.getStatus() != Appointment.AppointmentStatus.CANCELLED)
                    .filter(a -> a.getNailTech() != null && a.getNailTech().getId().equals(appt.getNailTech().getId()))
                    .anyMatch(a -> hasOverlapWithBuffer(a, newTime, newSlotEnd, 15));

            if (conflict) {
                return ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(Map.of("message", "The assigned technician is not available at this time. Please choose another time slot."));
            }
        }

        LocalDateTime oldTime = appt.getAppointmentTime();
        appt.setAppointmentTime(newTime);
        appt.setStatus(Appointment.AppointmentStatus.CONFIRMED);
        if (newTime.isAfter(LocalDateTime.now().plusHours(24))) {
            appt.setReminderSentAt(null);
        }
        String reason = body.containsKey("reason") ? String.valueOf(body.get("reason")) : "Rescheduled by customer via self-service portal";

        Appointment updated = appointmentRepository.save(appt);

        if (auditService != null) {
            Customer customer = null;
            if (appt.getCustomerEmail() != null && !appt.getCustomerEmail().isBlank()) {
                customer = customerRepository.findByEmail(appt.getCustomerEmail().trim()).orElse(null);
            }
            auditService.logActivity(
                    appt.getTenantId(),
                    customer != null ? customer.getId() : null,
                    updated.getId(),
                    updated.getCustomerName(),
                    updated.getCustomerEmail(),
                    updated.getCustomerPhone(),
                    "RESCHEDULED",
                    "CUSTOMER",
                    reason + " (New time: " + newTime + ")"
            );
        }

        if (notificationService != null) {
            try {
                notificationService.sendRescheduleNotice(updated, oldTime);
            } catch (Exception ignored) {
            }
        }

        return ResponseEntity.ok(Map.of(
                "message", "Appointment rescheduled successfully",
                "status", "CONFIRMED",
                "appointmentTime", newTime,
                "newAppointmentTime", newTime.toString(),
                "appointment", updated
        ));
    }

    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN', 'ADMIN', 'ROLE_STAFF', 'STAFF', 'ROLE_NAIL_TECH')")
    @Transactional
    @PatchMapping("/{id}/reschedule")
    public ResponseEntity<?> adminRescheduleAppointment(
            @PathVariable Long id,
            @RequestBody Map<String, Object> body,
            HttpServletRequest request
    ) {
        String tenantId = tenantContextResolver.resolveTenantId(request);
        Optional<Appointment> existingOpt = appointmentRepository.findByTenantIdAndId(tenantId, id);
        if (existingOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("message", "Appointment not found"));
        }

        Appointment appt = existingOpt.get();

        LocalDateTime newTime;
        if (body != null && (body.containsKey("appointmentTime") || body.containsKey("date") || body.containsKey("startTime") || body.containsKey("time"))) {
            try {
                if (body.containsKey("appointmentTime") && body.get("appointmentTime") != null && !String.valueOf(body.get("appointmentTime")).isBlank()) {
                    newTime = LocalDateTime.parse(String.valueOf(body.get("appointmentTime")));
                } else {
                    String dateStr = body.containsKey("date") ? String.valueOf(body.get("date")).trim() : appt.getAppointmentTime().toLocalDate().toString();
                    String timeStr = String.valueOf(body.get("startTime") != null ? body.get("startTime") : (body.get("time") != null ? body.get("time") : appt.getAppointmentTime().toLocalTime().toString())).trim();
                    if (!timeStr.contains(":")) timeStr += ":00";
                    if (timeStr.length() == 5) timeStr += ":00";
                    newTime = LocalDateTime.parse(dateStr + "T" + timeStr);
                }
            } catch (Exception e) {
                return ResponseEntity.badRequest().body(Map.of("message", "Invalid date/time format."));
            }
        } else {
            newTime = appt.getAppointmentTime();
        }

        // Optional technician reassignment
        if (body != null && body.containsKey("techId")) {
            Object rawTech = body.get("techId");
            if (rawTech == null || "-1".equals(String.valueOf(rawTech).trim()) || "null".equalsIgnoreCase(String.valueOf(rawTech).trim()) || String.valueOf(rawTech).isBlank()) {
                appt.setNailTech(null);
            } else {
                try {
                    Long techId = Long.parseLong(String.valueOf(rawTech).trim());
                    userRepository.findByTenantIdAndId(tenantId, techId).ifPresent(appt::setNailTech);
                } catch (Exception ignored) {
                }
            }
        }

        // Sunday validation
        if (newTime.getDayOfWeek() == java.time.DayOfWeek.SUNDAY) {
            return ResponseEntity.badRequest().body(Map.of("message", "Sundays are closed."));
        }

        // Conflict check
        if (appt.getNailTech() != null && appt.getNailTech().getId() != null) {
            if (staffDayOffRepository != null && staffDayOffRepository.existsByTenantIdAndStaffIdAndOffDate(tenantId, appt.getNailTech().getId(), newTime.toLocalDate())) {
                String techName = appt.getNailTech().getName() != null ? appt.getNailTech().getName() : appt.getNailTech().getUsername();
                return ResponseEntity.badRequest()
                        .body(Map.of("message", techName + " is off on this date. Please choose another specialist."));
            }

            int duration = (appt.getService() != null && appt.getService().getDurationMinutes() != null)
                    ? appt.getService().getDurationMinutes() : 45;
            LocalDateTime newSlotEnd = newTime.plusMinutes(duration);

            List<Appointment> dayAppts = appointmentRepository.findByTenantIdAndAppointmentTimeBetween(
                    tenantId,
                    newTime.toLocalDate().atStartOfDay(),
                    newTime.toLocalDate().plusDays(1).atStartOfDay()
            );

            boolean conflict = dayAppts.stream()
                    .filter(a -> !a.getId().equals(appt.getId()))
                    .filter(a -> a.getStatus() != Appointment.AppointmentStatus.CANCELLED)
                    .filter(a -> a.getNailTech() != null && a.getNailTech().getId().equals(appt.getNailTech().getId()))
                    .anyMatch(a -> hasOverlapWithBuffer(a, newTime, newSlotEnd, 15));

            if (conflict) {
                return ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(Map.of("message", "The technician is already booked at this time slot."));
            }
        }

        LocalDateTime oldTime = appt.getAppointmentTime();
        appt.setAppointmentTime(newTime);
        appt.setStatus(Appointment.AppointmentStatus.CONFIRMED);
        if (appt.getNailTech() != null && appt.getNailTech().getId() != null
                && appt.getNotes() != null && appt.getNotes().contains("[ANYONE AVAILABLE]")) {
            String cleanedNotes = appt.getNotes().replace("[ANYONE AVAILABLE]", "").replaceAll("\\s{2,}", " ").trim();
            appt.setNotes(cleanedNotes);
        }
        if (newTime.isAfter(LocalDateTime.now().plusHours(24))) {
            appt.setReminderSentAt(null);
        }

        String reason = body.containsKey("reason") ? String.valueOf(body.get("reason")) : "Rescheduled by admin";

        Appointment updated = appointmentRepository.save(appt);

        if (auditService != null) {
            Customer customer = null;
            if (appt.getCustomerEmail() != null && !appt.getCustomerEmail().isBlank()) {
                customer = customerRepository.findByEmail(appt.getCustomerEmail().trim()).orElse(null);
            }
            String performedBy = auditService.resolvePerformedBy("ADMIN");
            auditService.logActivity(
                    tenantId,
                    customer != null ? customer.getId() : null,
                    updated.getId(),
                    updated.getCustomerName(),
                    updated.getCustomerEmail(),
                    updated.getCustomerPhone(),
                    "RESCHEDULED",
                    performedBy,
                    reason + " (New time: " + newTime + ")"
            );
        }

        boolean notifyCustomer = true;
        if (body.containsKey("notifyCustomer")) {
            notifyCustomer = Boolean.parseBoolean(String.valueOf(body.get("notifyCustomer")));
        }

        if (notifyCustomer && notificationService != null) {
            try {
                notificationService.sendRescheduleNotice(updated, oldTime);
            } catch (Exception ignored) {
            }
        }

        return ResponseEntity.ok(Map.of(
                "message", "Appointment rescheduled successfully",
                "status", "CONFIRMED",
                "appointment", updated
        ));
    }

    /**
     * Reassigns an appointment to a specific staff member (or unassigns to 'Anyone Available')
     * with conflict checking against the target technician's active schedule.
     */
    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN', 'ADMIN', 'ROLE_STAFF', 'STAFF', 'ROLE_NAIL_TECH')")
    @Transactional
    @PatchMapping("/{id}/assign-tech")
    public ResponseEntity<?> assignTechnician(
            @PathVariable Long id,
            @RequestBody(required = false) Map<String, Object> body,
            @RequestParam(required = false) Long techId,
            HttpServletRequest request
    ) {
        String tenantId = tenantContextResolver.resolveTenantId(request);
        Optional<Appointment> existingOpt = appointmentRepository.findByTenantIdAndId(tenantId, id);
        if (existingOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("message", "Appointment not found"));
        }

        Appointment appt = existingOpt.get();
        Long targetTechId = techId;
        if (targetTechId == null && body != null && body.containsKey("techId")) {
            Object raw = body.get("techId");
            if (raw != null && !"-1".equals(String.valueOf(raw).trim()) && !"null".equalsIgnoreCase(String.valueOf(raw).trim()) && !String.valueOf(raw).isBlank()) {
                try {
                    targetTechId = Long.parseLong(String.valueOf(raw).trim());
                } catch (Exception ignored) {}
            }
        }

        UserEntity targetTech = null;
        if (targetTechId != null) {
            Optional<UserEntity> techOpt = userRepository.findByTenantIdAndId(tenantId, targetTechId);
            if (techOpt.isEmpty()) {
                return ResponseEntity.badRequest().body(Map.of("message", "Selected technician not found"));
            }
            targetTech = techOpt.get();
        }

        // Conflict check if assigned to a specific technician
        if (targetTech != null) {
            LocalDateTime apptTime = appt.getAppointmentTime();
            int duration = (appt.getService() != null && appt.getService().getDurationMinutes() != null)
                    ? appt.getService().getDurationMinutes() : 45;
            LocalDateTime slotEnd = apptTime.plusMinutes(duration);

            List<Appointment> dayAppts = appointmentRepository.findByTenantIdAndAppointmentTimeBetween(
                    tenantId,
                    apptTime.toLocalDate().atStartOfDay(),
                    apptTime.toLocalDate().plusDays(1).atStartOfDay()
            );

            Long techIdToCheck = targetTech.getId();
            if (staffDayOffRepository != null && staffDayOffRepository.existsByTenantIdAndStaffIdAndOffDate(tenantId, techIdToCheck, apptTime.toLocalDate())) {
                String techName = targetTech.getName() != null ? targetTech.getName() : targetTech.getUsername();
                return ResponseEntity.badRequest()
                        .body(Map.of("message", techName + " is off on this date. Please choose another specialist."));
            }
            boolean conflict = dayAppts.stream()
                    .filter(a -> !a.getId().equals(appt.getId()))
                    .filter(a -> a.getStatus() != Appointment.AppointmentStatus.CANCELLED)
                    .filter(a -> a.getNailTech() != null && a.getNailTech().getId().equals(techIdToCheck))
                    .anyMatch(a -> hasOverlapWithBuffer(a, apptTime, slotEnd, 15));

            if (conflict) {
                String techName = targetTech.getName() != null ? targetTech.getName() : targetTech.getUsername();
                return ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(Map.of("message", techName + " is already booked at this time slot."));
            }
        }

        String oldTechName = appt.getNailTech() != null ? (appt.getNailTech().getName() != null ? appt.getNailTech().getName() : appt.getNailTech().getUsername()) : "Anyone Available";
        String newTechName = targetTech != null ? (targetTech.getName() != null ? targetTech.getName() : targetTech.getUsername()) : "Anyone Available";

        appt.setNailTech(targetTech);
        String reason = (body != null && body.containsKey("reason")) ? String.valueOf(body.get("reason")) : "Reassigned from " + oldTechName + " to " + newTechName;
        if (targetTech != null && appt.getNotes() != null && appt.getNotes().contains("[ANYONE AVAILABLE]")) {
            String cleanedNotes = appt.getNotes().replace("[ANYONE AVAILABLE]", "").replaceAll("\\s{2,}", " ").trim();
            appt.setNotes(cleanedNotes);
        }

        Appointment updated = appointmentRepository.save(appt);

        if (auditService != null) {
            Customer customer = null;
            if (appt.getCustomerEmail() != null && !appt.getCustomerEmail().isBlank()) {
                customer = customerRepository.findByEmail(appt.getCustomerEmail().trim()).orElse(null);
            }
            String performedBy = auditService.resolvePerformedBy("ADMIN");
            auditService.logActivity(
                    tenantId,
                    customer != null ? customer.getId() : null,
                    updated.getId(),
                    updated.getCustomerName(),
                    updated.getCustomerEmail(),
                    updated.getCustomerPhone(),
                    "REASSIGNED",
                    performedBy,
                    reason
            );
        }

        return ResponseEntity.ok(Map.of(
                "message", "Appointment reassigned successfully to " + newTechName,
                "status", updated.getStatus().name(),
                "appointment", updated
        ));
    }

    @PostMapping({"/dispatch-reminders", "/admin/dispatch-reminders"})
    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN', 'ADMIN')")
    public ResponseEntity<?> dispatchReminders(HttpServletRequest request) {
        String tenantId = tenantContextResolver.resolveTenantId(request);
        if (reminderService != null) {
            Map<String, Object> result = reminderService.dispatchUpcomingReminders(tenantId);
            return ResponseEntity.ok(result);
        }
        return ResponseEntity.ok(Map.of("message", "Reminder service not active", "remindersSent", 0));
    }

    private static class ServiceSegmentConfig {
        Long serviceId;
        String serviceName;
        int durationMinutes;
        Long techId;
        String techName;
    }
}
