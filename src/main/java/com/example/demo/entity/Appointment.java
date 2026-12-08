package com.example.demo.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "appointments", indexes = @Index(name = "idx_appointments_tenant_id", columnList = "tenant_id"))
public class Appointment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "tenant_id", nullable = false, length = 64)
    private String tenantId = "default";

    @Column(nullable = false)
    private String customerName;

    @Column(nullable = false)
    private String customerPhone;

    @Column(name = "customer_email", nullable = true)
    private String customerEmail = "";

    @Column(nullable = false)
    private LocalDateTime appointmentTime;

    @Column(length = 1000)
    private String notes;

    @Column(length = 120)
    private String stationPreference;

    @Column(name = "cancellation_token", length = 64)
    private String cancellationToken;

    @Column(name = "reminder_sent_at")
    private LocalDateTime reminderSentAt;

    @Column(name = "medical_flags", length = 500)
    private String medicalFlags;

    @Column(name = "color_formula", length = 500)
    private String colorFormula;

    @Column(name = "group_booking_id", length = 64)
    private String groupBookingId;

    @Column(name = "group_guest_index")
    private Integer groupGuestIndex;

    @Column(name = "group_guest_count")
    private Integer groupGuestCount;

    @ManyToOne
    @JoinColumn(name = "service_id", nullable = false)
    private ServiceEntity service;

    @ManyToOne
    @JoinColumn(name = "nail_tech_id")
    private UserEntity nailTech; // <-- Added proper relationship annotations

    @Enumerated(EnumType.STRING)
    private AppointmentStatus status = AppointmentStatus.PENDING;

    @Transient
    private Long previousStaffId;

    @Transient
    private String previousStaffName;

    public enum AppointmentStatus {
        PENDING, CONFIRMED, COMPLETED, CANCELLED, NO_SHOW, RESCHEDULED
    }

    // Constructors
    public Appointment() {}

    // Getters and Setters
    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getCustomerName() { return customerName; }
    public void setCustomerName(String customerName) { this.customerName = customerName; }

    public String getCustomerPhone() { return customerPhone; }
    public void setCustomerPhone(String customerPhone) { this.customerPhone = customerPhone; }

    public String getCustomerEmail() { return customerEmail != null ? customerEmail : ""; }
    public void setCustomerEmail(String customerEmail) { this.customerEmail = customerEmail != null ? customerEmail.trim() : ""; }

    public LocalDateTime getAppointmentTime() { return appointmentTime; }
    public void setAppointmentTime(LocalDateTime appointmentTime) { this.appointmentTime = appointmentTime; }

    public String getNotes() { return notes; }
    public void setNotes(String notes) { this.notes = notes; }

    public String getStationPreference() { return stationPreference; }
    public void setStationPreference(String stationPreference) { this.stationPreference = stationPreference; }

    public String getCancellationToken() { return cancellationToken; }
    public void setCancellationToken(String cancellationToken) { this.cancellationToken = cancellationToken; }

    public LocalDateTime getReminderSentAt() { return reminderSentAt; }
    public void setReminderSentAt(LocalDateTime reminderSentAt) { this.reminderSentAt = reminderSentAt; }

    public String getMedicalFlags() { return medicalFlags; }
    public void setMedicalFlags(String medicalFlags) { this.medicalFlags = medicalFlags; }

    public String getColorFormula() { return colorFormula; }
    public void setColorFormula(String colorFormula) { this.colorFormula = colorFormula; }

    public String getGroupBookingId() { return groupBookingId; }
    public void setGroupBookingId(String groupBookingId) { this.groupBookingId = groupBookingId; }

    public Integer getGroupGuestIndex() { return groupGuestIndex; }
    public void setGroupGuestIndex(Integer groupGuestIndex) { this.groupGuestIndex = groupGuestIndex; }

    public Integer getGroupGuestCount() { return groupGuestCount; }
    public void setGroupGuestCount(Integer groupGuestCount) { this.groupGuestCount = groupGuestCount; }

    public ServiceEntity getService() { return service; }
    public void setService(ServiceEntity service) { this.service = service; }

    public UserEntity getNailTech() { return nailTech; }
    public void setNailTech(UserEntity nailTech) { this.nailTech = nailTech; }

    public AppointmentStatus getStatus() { return status; }
    public void setStatus(AppointmentStatus status) { this.status = status; }

    public String getTenantId() { return tenantId; }
    public void setTenantId(String tenantId) { this.tenantId = (tenantId == null || tenantId.isBlank()) ? "default" : tenantId.trim().toLowerCase(); }

    public Long getPreviousStaffId() { return previousStaffId; }
    public void setPreviousStaffId(Long previousStaffId) { this.previousStaffId = previousStaffId; }

    public String getPreviousStaffName() { return previousStaffName; }
    public void setPreviousStaffName(String previousStaffName) { this.previousStaffName = previousStaffName; }
}
