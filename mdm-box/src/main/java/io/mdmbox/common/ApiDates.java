package io.mdmbox.common;

import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Единый формат системных дат в API/outbox/CSV: ISO-8601 для конечных значений,
 * null для открытого интервала (PostgreSQL timestamptz 'infinity').
 */
public final class ApiDates {

    private ApiDates() {}

    public static String iso(String dbValue) {
        if (dbValue == null) {
            return null;
        }
        String value = dbValue.trim();
        if (value.isEmpty() || "infinity".equalsIgnoreCase(value)
                || "-infinity".equalsIgnoreCase(value)) {
            return null;
        }
        String normalized = value.replace(' ', 'T');
        if (normalized.matches(".*[+-]\\d{2}$")) {
            normalized += ":00";
        }
        try {
            return OffsetDateTime.parse(normalized).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        } catch (Exception e) {
            return value;
        }
    }
}
