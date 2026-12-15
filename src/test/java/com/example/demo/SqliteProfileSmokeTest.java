package com.example.demo;

import com.example.demo.controller.TenantConfigController;
import com.example.demo.repository.AppointmentRepository;
import com.example.demo.repository.ServiceRepository;
import com.example.demo.repository.TenantConfigRepository;
import com.example.demo.repository.UserRepository;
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

import java.nio.file.Files;
import java.nio.file.Path;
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
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }
}
