package com.example.demo.service;

import org.springframework.stereotype.Service;

import javax.print.Doc;
import javax.print.DocFlavor;
import javax.print.DocPrintJob;
import javax.print.PrintException;
import javax.print.PrintService;
import javax.print.PrintServiceLookup;
import javax.print.SimpleDoc;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Direct USB / OS thermal receipt printing using standard ESC/POS commands over javax.print.
 * Eliminates browser print-dialog pagination so 80mm thermal printers cut immediately after the receipt.
 */
@Service
public class ThermalPrintService {

    private static final int LINE_WIDTH = 48;

    // Standard ESC/POS command sequences
    private static final byte[] ESC_INIT = {0x1B, 0x40};
    private static final byte[] ESC_ALIGN_LEFT = {0x1B, 0x61, 0x00};
    private static final byte[] ESC_ALIGN_CENTER = {0x1B, 0x61, 0x01};
    private static final byte[] ESC_BOLD_ON = {0x1B, 0x45, 0x01};
    private static final byte[] ESC_BOLD_OFF = {0x1B, 0x45, 0x00};
    // Feed 3 lines and perform partial cut (GS V 66 0)
    private static final byte[] GS_FEED_AND_CUT = {0x0A, 0x0A, 0x0A, 0x1D, 0x56, 0x42, 0x00};

    public List<Map<String, Object>> listPrinters() {
        PrintService defaultSvc = PrintServiceLookup.lookupDefaultPrintService();
        String defaultName = defaultSvc != null ? defaultSvc.getName() : null;
        PrintService[] services = PrintServiceLookup.lookupPrintServices(null, null);

        List<Map<String, Object>> result = new ArrayList<>();
        if (services != null) {
            for (PrintService svc : services) {
                String name = svc.getName();
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("name", name);
                item.put("isDefault", defaultName != null && defaultName.equals(name));
                item.put("isThermalHint", isLikelyThermalPrinter(name));
                result.add(item);
            }
        }
        return result;
    }

    public String sendEodReportToPrinter(
            String printerName,
            String mode,
            String salonName,
            Map<String, Object> reportData
    ) throws PrintException {
        byte[] payload = buildEodEscPosBytes(salonName, mode, reportData);
        return sendRawBytes(printerName, payload);
    }

    public String sendRawBytes(String printerName, byte[] escPosBytes) throws PrintException {
        PrintService target = resolvePrintService(printerName);
        if (target == null) {
            throw new IllegalArgumentException(
                    (printerName != null && !printerName.isBlank())
                            ? ("Printer not found: " + printerName)
                            : "No printers found on this computer."
            );
        }
        DocFlavor flavor = DocFlavor.BYTE_ARRAY.AUTOSENSE;
        Doc doc = new SimpleDoc(escPosBytes, flavor, null);
        DocPrintJob job = target.createPrintJob();
        job.print(doc, null);
        return target.getName();
    }

    public byte[] buildEodEscPosBytes(String salonName, String mode, Map<String, Object> data) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String normalizedMode = mode != null ? mode.trim().toUpperCase(Locale.ROOT) : "Z_REPORT";
        String salon = (salonName != null && !salonName.isBlank()) ? salonName.trim() : "Nail Studio";
        Map<String, Object> safeData = data != null ? data : Map.of();

        boolean printZ = "Z_REPORT".equals(normalizedMode) || "ALL".equals(normalizedMode);
        boolean printSlips = "STAFF_SLIPS".equals(normalizedMode) || "ALL".equals(normalizedMode);

        if (printZ) {
            appendZReport(out, salon, safeData);
        }

        if (printSlips) {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> staffPayouts = safeData.get("staffPayouts") instanceof List
                    ? (List<Map<String, Object>>) safeData.get("staffPayouts")
                    : List.of();
            for (Map<String, Object> staff : staffPayouts) {
                appendStaffSlip(out, salon, safeData, staff);
            }
        }

        return out.toByteArray();
    }

    private void appendZReport(ByteArrayOutputStream out, String salon, Map<String, Object> data) {
        writeBytes(out, ESC_INIT);
        writeBytes(out, ESC_ALIGN_CENTER);
        writeBytes(out, ESC_BOLD_ON);
        writeLine(out, salon);
        writeBytes(out, ESC_BOLD_OFF);
        String date = strVal(data.get("date"), "");
        boolean isMultiDay = Boolean.TRUE.equals(data.get("isMultiDay")) || date.contains(" to ");
        writeLine(out, isMultiDay ? "*** PERIOD Z-REPORT ***" : "*** DAILY Z-REPORT (CLOSE) ***");
        String time = LocalTime.now().format(DateTimeFormatter.ofPattern("h:mm a"));
        writeLine(out, (isMultiDay ? "Period: " : "Date: ") + date);
        writeLine(out, "Printed: " + time + "  Tenant: " + strVal(data.get("tenantId"), "default"));

        writeBytes(out, ESC_ALIGN_LEFT);
        writeDashedDivider(out);
        writePair(out, "Total Invoices / Appts:", strVal(data.get("transactionCount"), "0"));
        writePair(out, "Net Service Sales:", money(data.get("totalServiceSales")));
        writePair(out, "Sales Tax Collected:", money(data.get("totalTaxCollected")));
        writePair(out, "Total Tips Collected:", money(data.get("totalTipsCollected")));
        writePair(out, "Discounts Given:", "-" + money(data.get("totalDiscountsGiven")));
        writeDoubleDivider(out);

        writeBytes(out, ESC_BOLD_ON);
        writePair(out, "GROSS REVENUE:", money(data.get("totalGrossRevenue")));
        writeBytes(out, ESC_BOLD_OFF);
        writeDashedDivider(out);

        if (data.get("paymentBreakdown") instanceof Map<?, ?> breakdown && !breakdown.isEmpty()) {
            writeBytes(out, ESC_BOLD_ON);
            writeLine(out, "PAYMENT TENDER BREAKDOWN:");
            writeBytes(out, ESC_BOLD_OFF);
            for (Map.Entry<?, ?> entry : breakdown.entrySet()) {
                if (entry.getValue() instanceof Map<?, ?> item) {
                    double total = numVal(item.get("total"));
                    int count = (int) numVal(item.get("count"));
                    if (total > 0 || count > 0) {
                        String method = String.valueOf(entry.getKey()).replace('_', ' ');
                        writePair(out, method + " (" + count + "):", money(total));
                    }
                }
            }
            writeDashedDivider(out);
        }

        writeBytes(out, ESC_BOLD_ON);
        writeLine(out, "CASH DRAWER RECONCILIATION:");
        writeBytes(out, ESC_BOLD_OFF);
        double expectedCash = numVal(data.get("expectedCash"));
        double actualCash = data.get("actualCash") != null ? numVal(data.get("actualCash")) : expectedCash;
        double variance = numVal(data.get("cashVariance"));
        writePair(out, "Opening Cash Float:", money(data.get("openingFloat")));
        writePair(out, "Cash Sales Collected:", "+" + money(data.get("cashCollected")));
        writePair(out, "Expected Drawer Total:", money(expectedCash));
        writePair(out, "Actual Cash Counted:", money(actualCash));
        writePair(out, "Over / Short Variance:", (variance >= 0 ? "+" : "-") + money(Math.abs(variance)));
        writeDashedDivider(out);

        writeBytes(out, ESC_BOLD_ON);
        writeLine(out, "STAFF COMMISSION SUMMARY:");
        writeBytes(out, ESC_BOLD_OFF);
        writePair(out, "Total Technician Earnings:", money(data.get("totalCommissionPaid")));
        writePair(out, "Total Tips Distributed:", money(data.get("totalTipsCollected")));
        writePair(out, "Salon House Retained Cut:", money(data.get("totalSalonHouseShare")));
        writeDoubleDivider(out);
        writeLine(out, "");
        writeLine(out, "Manager Signature: _____________________________");
        writeLine(out, "Print Name: ____________________________________");

        writeBytes(out, GS_FEED_AND_CUT);
    }

    private void appendStaffSlip(
            ByteArrayOutputStream out,
            String salon,
            Map<String, Object> data,
            Map<String, Object> staff
    ) {
        writeBytes(out, ESC_INIT);
        writeBytes(out, ESC_ALIGN_CENTER);
        writeBytes(out, ESC_BOLD_ON);
        writeLine(out, salon);
        writeBytes(out, ESC_BOLD_OFF);
        String date = strVal(data.get("date"), "");
        boolean isMultiDay = Boolean.TRUE.equals(data.get("isMultiDay")) || date.contains(" to ");
        writeLine(out, isMultiDay ? "*** PERIOD PAYOUT SLIP ***" : "*** TECHNICIAN PAYOUT SLIP ***");
        writeLine(out, (isMultiDay ? "Period: " : "Date: ") + date);

        writeBytes(out, ESC_ALIGN_LEFT);
        writeDashedDivider(out);
        writePair(out, "Technician:", strVal(staff.get("nailTechName"), "Nail Tech"));
        writePair(out, "Commission Rate:", String.format(Locale.US, "%.0f%%", numVal(staff.get("commissionRate"), 60.0)));
        writePair(out, "Completed Appointments:", strVal(staff.get("appointmentsCount"), "0"));
        writePair(out, "Total Service Sales:", money(staff.get("serviceSales")));
        writeDashedDivider(out);
        writePair(out, "Commission Earned:", money(staff.get("commissionEarned")));
        writePair(out, "Card Tips (From Salon):", money(staff.get("cardTips")));
        writePair(out, "Cash Tips:", money(staff.get("cashTips")));
        writePair(out, "Total Tips:", money(staff.get("totalTips")));
        writeDoubleDivider(out);

        writeBytes(out, ESC_BOLD_ON);
        writePair(out, "TOTAL PAYOUT TAKE-HOME:", money(staff.get("totalStaffPayout")));
        writeBytes(out, ESC_BOLD_OFF);
        writeDashedDivider(out);
        writeLine(out, "I confirm service & tip totals are correct:");
        writeLine(out, "");
        writeLine(out, "Technician Signature: __________________________");
        writeLine(out, "Manager Approval:     __________________________");

        writeBytes(out, GS_FEED_AND_CUT);
    }

    private PrintService resolvePrintService(String printerName) {
        PrintService[] services = PrintServiceLookup.lookupPrintServices(null, null);
        if (printerName != null && !printerName.isBlank() && services != null) {
            String target = printerName.trim();
            for (PrintService svc : services) {
                if (svc.getName().equalsIgnoreCase(target)) {
                    return svc;
                }
            }
            for (PrintService svc : services) {
                if (svc.getName().toLowerCase(Locale.ROOT).contains(target.toLowerCase(Locale.ROOT))) {
                    return svc;
                }
            }
        }
        PrintService def = PrintServiceLookup.lookupDefaultPrintService();
        if (def != null) return def;
        return (services != null && services.length > 0) ? services[0] : null;
    }

    private boolean isLikelyThermalPrinter(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.contains("pos")
                || lower.contains("thermal")
                || lower.contains("receipt")
                || lower.contains("80")
                || lower.contains("58")
                || lower.contains("tm-")
                || lower.contains("xp-")
                || lower.contains("tsp")
                || lower.contains("epson")
                || lower.contains("star")
                || lower.contains("bixolon")
                || lower.contains("munbyn")
                || lower.contains("rongta");
    }

    private void writePair(ByteArrayOutputStream out, String left, String right) {
        String l = left != null ? left : "";
        String r = right != null ? right : "";
        int spaces = Math.max(1, LINE_WIDTH - l.length() - r.length());
        writeLine(out, l + " ".repeat(spaces) + r);
    }

    private void writeDashedDivider(ByteArrayOutputStream out) {
        writeLine(out, "-".repeat(LINE_WIDTH));
    }

    private void writeDoubleDivider(ByteArrayOutputStream out) {
        writeLine(out, "=".repeat(LINE_WIDTH));
    }

    private void writeLine(ByteArrayOutputStream out, String text) {
        writeBytes(out, (text + "\n").getBytes(StandardCharsets.US_ASCII));
    }

    private void writeBytes(ByteArrayOutputStream out, byte[] bytes) {
        out.write(bytes, 0, bytes.length);
    }

    private String money(Object val) {
        return String.format(Locale.US, "$%.2f", numVal(val));
    }

    private double numVal(Object val) {
        return numVal(val, 0.0);
    }

    private double numVal(Object val, double fallback) {
        if (val == null) return fallback;
        if (val instanceof Number n) return n.doubleValue();
        try {
            return Double.parseDouble(String.valueOf(val));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private String strVal(Object val, String fallback) {
        if (val == null) return fallback;
        String s = String.valueOf(val).trim();
        return s.isEmpty() ? fallback : s;
    }
}
