package com.example.demo.service;

import org.springframework.stereotype.Service;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class SqliteSqlBackupService {

    public byte[] exportSqlDump(DataSource dataSource) throws SQLException {
        StringBuilder sb = new StringBuilder(64 * 1024);
        sb.append("-- Nail Studio SQLite SQL Backup\n");
        sb.append("-- Exported at: ").append(LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)).append("\n");
        sb.append("PRAGMA foreign_keys = OFF;\n\n");

        List<TableMeta> tables = new ArrayList<>();
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(
                     "SELECT name, sql FROM sqlite_master " +
                     "WHERE type = 'table' AND name NOT LIKE 'sqlite_%' " +
                     "ORDER BY name"
             )) {
            while (rs.next()) {
                String name = rs.getString("name");
                String createSql = rs.getString("sql");
                if (name != null && !name.isBlank()) {
                    tables.add(new TableMeta(name, createSql));
                }
            }

            sb.append("-- Tables: ").append(tables.size()).append("\n\n");

            for (TableMeta table : tables) {
                String quotedTable = quoteIdent(table.name());
                sb.append("-- Table: ").append(table.name()).append("\n");
                if (table.createSql() != null && !table.createSql().isBlank()) {
                    String ddl = table.createSql().trim();
                    if (!ddl.toUpperCase().startsWith("CREATE TABLE IF NOT EXISTS")) {
                        ddl = ddl.replaceFirst("(?i)^CREATE\\s+TABLE\\s+", "CREATE TABLE IF NOT EXISTS ");
                    }
                    sb.append(ddl);
                    if (!ddl.endsWith(";")) sb.append(';');
                    sb.append('\n');
                }
                sb.append("DELETE FROM ").append(quotedTable).append(";\n");

                try (Statement dataStmt = conn.createStatement();
                     ResultSet dataRs = dataStmt.executeQuery("SELECT * FROM " + quotedTable)) {
                    ResultSetMetaData meta = dataRs.getMetaData();
                    int colCount = meta.getColumnCount();
                    StringBuilder colList = new StringBuilder();
                    for (int i = 1; i <= colCount; i++) {
                        if (i > 1) colList.append(", ");
                        colList.append(quoteIdent(meta.getColumnName(i)));
                    }

                    while (dataRs.next()) {
                        sb.append("INSERT INTO ").append(quotedTable)
                          .append(" (").append(colList).append(") VALUES (");
                        for (int i = 1; i <= colCount; i++) {
                            if (i > 1) sb.append(", ");
                            sb.append(formatSqlLiteral(dataRs.getObject(i)));
                        }
                        sb.append(");\n");
                    }
                }
                sb.append('\n');
            }

            // Preserve SQLite AUTOINCREMENT counters if sqlite_sequence exists
            boolean hasSeqTable = false;
            try (Statement seqCheck = conn.createStatement();
                 ResultSet seqRs = seqCheck.executeQuery(
                         "SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'sqlite_sequence'")) {
                hasSeqTable = seqRs.next();
            }
            if (hasSeqTable) {
                sb.append("-- Reset AUTOINCREMENT sequences\n");
                sb.append("DELETE FROM \"sqlite_sequence\";\n");
                try (Statement seqStmt = conn.createStatement();
                     ResultSet seqRs = seqStmt.executeQuery("SELECT name, seq FROM \"sqlite_sequence\"")) {
                    while (seqRs.next()) {
                        sb.append("INSERT INTO \"sqlite_sequence\" (\"name\", \"seq\") VALUES (")
                          .append(formatSqlLiteral(seqRs.getString("name")))
                          .append(", ")
                          .append(seqRs.getLong("seq"))
                          .append(");\n");
                    }
                }
                sb.append('\n');
            }
        }

        sb.append("PRAGMA foreign_keys = ON;\n");
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    public Map<String, Object> importSqlDump(DataSource dataSource, String sqlContent) throws SQLException {
        if (sqlContent == null || sqlContent.isBlank()) {
            throw new IllegalArgumentException("SQL backup file is empty.");
        }

        List<String> statements = parseSqlStatements(sqlContent);
        if (statements.isEmpty()) {
            throw new IllegalArgumentException("No executable SQL statements found in file.");
        }

        int executed = 0;
        int insertedRows = 0;

        try (Connection conn = dataSource.getConnection()) {
            boolean originalAutoCommit = conn.getAutoCommit();
            try (Statement fkOff = conn.createStatement()) {
                fkOff.execute("PRAGMA foreign_keys = OFF");
            }
            conn.setAutoCommit(false);
            try (Statement stmt = conn.createStatement()) {
                for (String sql : statements) {
                    String trimmed = sql.trim();
                    if (trimmed.isEmpty()) continue;
                    String upper = trimmed.toUpperCase();
                    if (upper.startsWith("PRAGMA FOREIGN_KEYS")
                            || upper.equals("BEGIN")
                            || upper.startsWith("BEGIN ")
                            || upper.equals("COMMIT")
                            || upper.equals("ROLLBACK")) {
                        continue;
                    }
                    stmt.execute(trimmed);
                    executed++;
                    if (upper.startsWith("INSERT ")) {
                        insertedRows++;
                    }
                }
                conn.commit();
            } catch (Exception ex) {
                try {
                    conn.rollback();
                } catch (SQLException ignored) {
                }
                if (ex instanceof SQLException se) throw se;
                throw new SQLException("SQL import failed: " + ex.getMessage(), ex);
            } finally {
                try {
                    conn.setAutoCommit(originalAutoCommit);
                } catch (SQLException ignored) {
                }
                try (Statement fkOn = conn.createStatement()) {
                    fkOn.execute("PRAGMA foreign_keys = ON");
                } catch (SQLException ignored) {
                }
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("statementsExecuted", executed);
        result.put("rowsInserted", insertedRows);
        result.put("message", "SQL database imported successfully (" + executed + " statements, " + insertedRows + " rows inserted).");
        return result;
    }

    /**
     * Splits SQL text on semicolons while respecting single-quoted strings (including '' escapes),
     * double-quoted identifiers, -- line comments, and /* ... * / block comments.
     */
    List<String> parseSqlStatements(String sql) {
        List<String> result = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inSingleQuote = false;
        boolean inDoubleQuote = false;
        boolean inLineComment = false;
        boolean inBlockComment = false;
        int len = sql.length();

        for (int i = 0; i < len; i++) {
            char c = sql.charAt(i);
            char next = (i + 1 < len) ? sql.charAt(i + 1) : '\0';

            if (inLineComment) {
                if (c == '\n') {
                    inLineComment = false;
                    current.append(c);
                }
                continue;
            }
            if (inBlockComment) {
                if (c == '*' && next == '/') {
                    inBlockComment = false;
                    i++;
                }
                continue;
            }

            if (!inSingleQuote && !inDoubleQuote) {
                if (c == '-' && next == '-') {
                    inLineComment = true;
                    i++;
                    continue;
                }
                if (c == '/' && next == '*') {
                    inBlockComment = true;
                    i++;
                    continue;
                }
            }

            if (c == '\'' && !inDoubleQuote) {
                current.append(c);
                if (inSingleQuote && next == '\'') {
                    current.append(next);
                    i++;
                } else {
                    inSingleQuote = !inSingleQuote;
                }
                continue;
            }

            if (c == '"' && !inSingleQuote) {
                current.append(c);
                if (inDoubleQuote && next == '"') {
                    current.append(next);
                    i++;
                } else {
                    inDoubleQuote = !inDoubleQuote;
                }
                continue;
            }

            if (c == ';' && !inSingleQuote && !inDoubleQuote) {
                String stmt = current.toString().trim();
                if (!stmt.isEmpty()) {
                    result.add(stmt);
                }
                current.setLength(0);
                continue;
            }

            current.append(c);
        }

        String trailing = current.toString().trim();
        if (!trailing.isEmpty()) {
            result.add(trailing);
        }
        return result;
    }

    private static String quoteIdent(String ident) {
        return "\"" + ident.replace("\"", "\"\"") + "\"";
    }

    private static String formatSqlLiteral(Object value) {
        if (value == null) return "NULL";
        if (value instanceof Boolean b) return b ? "1" : "0";
        if (value instanceof Integer
                || value instanceof Long
                || value instanceof Short
                || value instanceof Byte
                || value instanceof BigInteger
                || value instanceof BigDecimal) {
            return value.toString();
        }
        if (value instanceof Double d) {
            return Double.isFinite(d) ? d.toString() : "NULL";
        }
        if (value instanceof Float f) {
            return Float.isFinite(f) ? f.toString() : "NULL";
        }
        if (value instanceof byte[] bytes) {
            StringBuilder hex = new StringBuilder(bytes.length * 2 + 3);
            hex.append("X'");
            for (byte b : bytes) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            hex.append('\'');
            return hex.toString();
        }
        return "'" + value.toString().replace("'", "''") + "'";
    }

    private record TableMeta(String name, String createSql) {}
}
