package io.mdmbox.records.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

/**
 * Идентификатор строки CSV-файла для журнала идемпотентности.
 *
 * Включает имя файла, номер строки и SHA-256 заголовка и значений строки:
 * повторная загрузка того же файла даёт те же идентификаторы (OK_EXISTING),
 * а исправленная строка с тем же именем файла получает новый идентификатор
 * и обрабатывается заново, не натыкаясь на старый REJECTED в журнале.
 */
final class CsvRequestIds {

    private CsvRequestIds() {}

    static String rowId(String filename, int rowNumber, List<String> header, List<String> values) {
        StringBuilder canonical = new StringBuilder();
        for (String cell : header) {
            canonical.append(cell.length()).append(':').append(cell).append('|');
        }
        canonical.append('=');
        for (String cell : values) {
            canonical.append(cell.length()).append(':').append(cell).append('|');
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            return "%s:%d:%s".formatted(filename, rowNumber, HexFormat.of().formatHex(digest, 0, 8));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 недоступен", e);
        }
    }
}
