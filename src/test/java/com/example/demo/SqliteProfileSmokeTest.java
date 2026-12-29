package com.example.demo;

import com.example.demo.controller.PosFinancialController;
import com.example.demo.controller.TenantConfigController;
import com.example.demo.controller.UserController;
import com.example.demo.dto.PasswordChangeDto;
import com.example.demo.entity.AppointmentTransaction;
import com.example.demo.repository.AppointmentRepository;
import com.example.demo.repository.AppointmentTransactionRepository;
import com.example.demo.repository.ServiceRepository;
import com.example.demo.repository.TenantConfigRepository;
import com.example.demo.repository.UserRepository;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("sqlite")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SqliteProfileSmokeTest {

    @TempDir(cleanup = CleanupMode.NEVER)
    static Path tempDir;

    static Path dbFile;

    @DynamicPropertySource
    static void sqliteProps(DynamicPropertyRegistry registry) {
        dbFile = tempDir.resolve("test-salon.db");
        registry.add("spring.datasource.url",
                () -> "jdbc:sqlite:" + dbFile.toAbsolutePath() + "?journal_mode=WAL&busy_timeout=5000");
    }

    @Autowired
    private ServiceRepository serviceRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private TenantConfigRepository tenantConfigRepository;

    @Autowired
    private AppointmentRepository appointmentRepository;

    @Autowired
    private TenantConfigController tenantConfigController;

    @Autowired
    private AppointmentTransactionRepository transactionRepository;

    @Autowired
    private PosFinancialController posFinancialController;

    @Autowired
    private UserController userController;

    @Test
    void contextLoadsAndSeedsSqliteDatabaseAndExportsBackupCleanly() {
        assertTrue(Files.exists(dbFile), "SQLite database file should be created");
        assertTrue(serviceRepository.count() > 0, "Services should be seeded in SQLite");
        assertTrue(userRepository.count() > 0, "Users/staff should be seeded in SQLite");
        assertTrue(tenantConfigRepository.count() > 0, "TenantConfig should be seeded in SQLite");
        assertTrue(appointmentRepository.count() >= 0);

        ResponseEntity<Map<String, Object>> infoResp = tenantConfigController.getPublicServerInfo(new MockHttpServletRequest());
        assertEquals(200, infoResp.getStatusCode().value());
        assertEquals(true, infoResp.getBody().get("isSqlite"));

        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                        "admin",
                        "pw",
                        java.util.List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ADMIN"))
                )
        );
        try {
            ResponseEntity<?> backupResp = tenantConfigController.downloadSqliteBackup();
            assertEquals(200, backupResp.getStatusCode().value());
            ByteArrayResource res = (ByteArrayResource) backupResp.getBody();
            byte[] backupBytes = res.getByteArray();
            assertTrue(backupBytes.length > 4096, "Exported SQLite backup should be a non-empty .db file");

            Path restoredDb = tempDir.resolve("restored-salon-data.db");
            Files.write(restoredDb, backupBytes);
            try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + restoredDb.toAbsolutePath());
                 Statement stmt = conn.createStatement()) {
                try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM services")) {
                    assertTrue(rs.next() && rs.getInt(1) == serviceRepository.count(), "Restored DB should preserve seeded services");
                }
                try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM users")) {
                    assertTrue(rs.next() && rs.getInt(1) == userRepository.count(), "Restored DB should preserve seeded users");
                }
            }
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test
    void adminCanChangeDefaultPasswordAndEodGateRejectsOldAndHardcodedPasswords() {
        UserDetails emailAdmin = User.withUsername("admin@jennysnailstudio.com")
                .password("")
                .authorities("ROLE_ADMIN")
                .build();
        UserDetails shortAdmin = User.withUsername("admin")
                .password("")
                .authorities("ROLE_ADMIN")
                .build();

        PasswordChangeDto dto1 = new PasswordChangeDto();
        dto1.setCurrentPassword("adminSecurePass123!");
        dto1.setNewPassword("SalonOwner2027!");
        assertEquals(200, userController.changePassword(emailAdmin, dto1).getStatusCode().value());

        PasswordChangeDto dto2 = new PasswordChangeDto();
        dto2.setCurrentPassword("admin123");
        dto2.setNewPassword("SalonOwner2027!");
        assertEquals(200, userController.changePassword(shortAdmin, dto2).getStatusCode().value());

        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("X-Tenant-ID", "default");
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                        "admin@jennysnailstudio.com",
                        "pw",
                        java.util.List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ADMIN"))
                )
        );
        try {
            ResponseEntity<?> newOk = posFinancialController.verifyOwnerPassword(Map.of("password", "SalonOwner2027!"), req);
            assertEquals(200, newOk.getStatusCode().value());

            ResponseEntity<?> oldRejected = posFinancialController.verifyOwnerPassword(Map.of("password", "adminSecurePass123!"), req);
            assertEquals(401, oldRejected.getStatusCode().value());

            ResponseEntity<?> fallbackRejected = posFinancialController.verifyOwnerPassword(Map.of("password", "admin123"), req);
            assertEquals(401, fallbackRejected.getStatusCode().value());
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }

        // Restore original passwords so test order does not affect other test assumptions
        PasswordChangeDto revert1 = new PasswordChangeDto();
        revert1.setCurrentPassword("SalonOwner2027!");
        revert1.setNewPassword("adminSecurePass123!");
        assertEquals(200, userController.changePassword(emailAdmin, revert1).getStatusCode().value());

        PasswordChangeDto revert2 = new PasswordChangeDto();
        revert2.setCurrentPassword("SalonOwner2027!");
        revert2.setNewPassword("admin123");
        assertEquals(200, userController.changePassword(shortAdmin, revert2).getStatusCode().value());
    }

    @Test
    @SuppressWarnings("unchecked")
    void dailySummarySupportsTodayThisWeekLastWeekAndCustomRangeInSqlite() {
        LocalDate today = LocalDate.now();
        LocalDate thisWeekStart = today.with(DayOfWeek.MONDAY);
        LocalDate lastWeekStart = thisWeekStart.minusWeeks(1);
        LocalDate lastWeekEnd = thisWeekStart.minusDays(1);

        AppointmentTransaction txToday = new AppointmentTransaction();
        txToday.setTenantId("default");
        txToday.setAppointmentId(9001L);
        txToday.setNailTechId(1L);
        txToday.setNailTechName("Alice");
        txToday.setSubtotal(new BigDecimal("50.00"));
        txToday.setTaxAmount(BigDecimal.ZERO);
        txToday.setTipAmount(new BigDecimal("10.00"));
        txToday.setDiscountAmount(BigDecimal.ZERO);
        txToday.setTotalAmount(new BigDecimal("60.00"));
        txToday.setPaymentMethod("CARD");
        txToday.setCreatedAt(today.atTime(12, 0));

        AppointmentTransaction txLastWeek = new AppointmentTransaction();
        txLastWeek.setTenantId("default");
        txLastWeek.setAppointmentId(9002L);
        txLastWeek.setNailTechId(2L);
        txLastWeek.setNailTechName("Bob");
        txLastWeek.setSubtotal(new BigDecimal("80.00"));
        txLastWeek.setTaxAmount(BigDecimal.ZERO);
        txLastWeek.setTipAmount(new BigDecimal("15.00"));
        txLastWeek.setDiscountAmount(BigDecimal.ZERO);
        txLastWeek.setTotalAmount(new BigDecimal("95.00"));
        txLastWeek.setPaymentMethod("CASH");
        txLastWeek.setCreatedAt(lastWeekStart.plusDays(2).atTime(15, 30));

        transactionRepository.saveAll(List.of(txToday, txLastWeek));

        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("X-Tenant-ID", "default");

        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                        "admin",
                        "pw",
                        java.util.List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ADMIN"))
                )
        );
        try {
            Map<String, Object> todayBody = (Map<String, Object>) posFinancialController.getDailySummary(null, today, today, req).getBody();
            assertEquals(1, todayBody.get("transactionCount"));
            assertEquals(1, ((List<?>) todayBody.get("staffPayouts")).size());

            Map<String, Object> thisWeekBody = (Map<String, Object>) posFinancialController.getDailySummary(null, thisWeekStart, today, req).getBody();
            assertEquals(1, thisWeekBody.get("transactionCount"));
            assertEquals(1, ((List<?>) thisWeekBody.get("staffPayouts")).size());

            Map<String, Object> lastWeekBody = (Map<String, Object>) posFinancialController.getDailySummary(null, lastWeekStart, lastWeekEnd, req).getBody();
            assertEquals(1, lastWeekBody.get("transactionCount"));
            assertEquals(1, ((List<?>) lastWeekBody.get("staffPayouts")).size());

            Map<String, Object> customBody = (Map<String, Object>) posFinancialController.getDailySummary(null, lastWeekStart, today, req).getBody();
            assertEquals(2, customBody.get("transactionCount"));
            assertEquals(2, ((List<?>) customBody.get("staffPayouts")).size());
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test
    void staffCannotAccessAdminOnlyPosReportsOrEodEndpoints() {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("X-Tenant-ID", "default");
        LocalDate today = LocalDate.now();

        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                        "staff_tech",
                        "pw",
                        java.util.List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_NAIL_TECH"))
                )
        );
        try {
            org.junit.jupiter.api.Assertions.assertThrows(
                    org.springframework.security.access.AccessDeniedException.class,
                    () -> posFinancialController.getDailySummary(null, today, today, req)
            );
            org.junit.jupiter.api.Assertions.assertThrows(
                    org.springframework.security.access.AccessDeniedException.class,
                    () -> posFinancialController.getPayrollReport(today, today, null, req)
            );
            org.junit.jupiter.api.Assertions.assertThrows(
                    org.springframework.security.access.AccessDeniedException.class,
                    () -> posFinancialController.exportPayrollCsv(today, today, null, req)
            );
            org.junit.jupiter.api.Assertions.assertThrows(
                    org.springframework.security.access.AccessDeniedException.class,
                    () -> posFinancialController.closeRegister(Map.of(), req)
            );
            org.junit.jupiter.api.Assertions.assertThrows(
                    org.springframework.security.access.AccessDeniedException.class,
                    () -> posFinancialController.getSalonAnalytics(30, req)
            );
            org.junit.jupiter.api.Assertions.assertThrows(
                    org.springframework.security.access.AccessDeniedException.class,
                    () -> posFinancialController.printEodDirectToUsb(Map.of())
            );
            org.junit.jupiter.api.Assertions.assertThrows(
                    org.springframework.security.access.AccessDeniedException.class,
                    () -> posFinancialController.listOsPrinters()
            );
            org.junit.jupiter.api.Assertions.assertThrows(
                    org.springframework.security.access.AccessDeniedException.class,
                    () -> posFinancialController.listTransactions(today, req)
            );
            org.junit.jupiter.api.Assertions.assertThrows(
                    org.springframework.security.access.AccessDeniedException.class,
                    () -> tenantConfigController.downloadSqliteSqlBackup()
            );
            org.junit.jupiter.api.Assertions.assertThrows(
                    org.springframework.security.access.AccessDeniedException.class,
                    () -> tenantConfigController.importSqliteSqlBackup(
                            new org.springframework.mock.web.MockMultipartFile(
                                    "file", "backup.sql", "application/sql", "SELECT 1;".getBytes(java.nio.charset.StandardCharsets.UTF_8)
                            )
                    )
            );
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void sqlBackupExportAndImportRoundTripRestoresAllDataInSqlite() {
        long originalServiceCount = serviceRepository.count();
        long originalUserCount = userRepository.count();

        AppointmentTransaction tx = new AppointmentTransaction();
        tx.setTenantId("default");
        tx.setAppointmentId(99887L);
        tx.setNailTechId(1L);
        tx.setNailTechName("SqlBackupTestTech");
        tx.setSubtotal(new BigDecimal("42.00"));
        tx.setTaxAmount(BigDecimal.ZERO);
        tx.setTipAmount(new BigDecimal("8.00"));
        tx.setDiscountAmount(BigDecimal.ZERO);
        tx.setTotalAmount(new BigDecimal("50.00"));
        tx.setPaymentMethod("CASH");
        tx.setCreatedAt(LocalDate.now().atTime(11, 15));
        transactionRepository.save(tx);
        long txCountBeforeExport = transactionRepository.count();

        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                        "admin",
                        "pw",
                        java.util.List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ADMIN"))
                )
        );
        try {
            ResponseEntity<?> exportResp = tenantConfigController.downloadSqliteSqlBackup();
            assertEquals(200, exportResp.getStatusCode().value());
            ByteArrayResource res = (ByteArrayResource) exportResp.getBody();
            byte[] sqlBytes = res.getByteArray();
            String sqlText = new String(sqlBytes, java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(sqlText.contains("INSERT INTO \"services\""), "SQL dump should contain services inserts");
            assertTrue(sqlText.contains("SqlBackupTestTech"), "SQL dump should contain saved transaction");

            // Wipe transactions, then import SQL backup to restore them
            transactionRepository.deleteAll();
            assertEquals(0, transactionRepository.count());

            org.springframework.mock.web.MockMultipartFile sqlFile = new org.springframework.mock.web.MockMultipartFile(
                    "file", "salon-backup.sql", "application/sql", sqlBytes
            );
            ResponseEntity<?> importResp = tenantConfigController.importSqliteSqlBackup(sqlFile);
            assertEquals(200, importResp.getStatusCode().value());
            Map<String, Object> body = (Map<String, Object>) importResp.getBody();
            assertTrue(((Number) body.get("statementsExecuted")).intValue() > 0);

            assertEquals(originalServiceCount, serviceRepository.count());
            assertEquals(originalUserCount, userRepository.count());
            assertEquals(txCountBeforeExport, transactionRepository.count());

            // Clean up safety .db snapshot if created in working directory during test
            Object safetyBackup = body.get("safetyBackup");
            if (safetyBackup != null) {
                try {
                    Files.deleteIfExists(Path.of(safetyBackup.toString()));
                } catch (Exception ignored) {
                }
            }
        } finally {
            transactionRepository.deleteAll();
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }
}
