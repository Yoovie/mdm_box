package io.mdmbox.records.service;

import java.io.BufferedReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import io.mdmbox.common.ApiException;

final class CsvParser {

    private final BufferedReader reader;

    CsvParser(BufferedReader reader) {
        this.reader = reader;
    }

    List<String> readRow() throws IOException {
        String line;
        do {
            line = reader.readLine();
            if (line == null) {
                return null;
            }
        } while (line.isEmpty());

        StringBuilder record = new StringBuilder(line);
        while (!isComplete(record)) {
            String continuation = reader.readLine();
            if (continuation == null) {
                throw new ApiException("незакрытая кавычка в CSV");
            }
            record.append('\n').append(continuation);
        }
        return parse(record.toString());
    }

    private boolean isComplete(CharSequence record) {
        boolean quoted = false;
        for (int i = 0; i < record.length(); i++) {
            if (record.charAt(i) != '"') {
                continue;
            }
            if (quoted && i + 1 < record.length() && record.charAt(i + 1) == '"') {
                i++;
            } else {
                quoted = !quoted;
            }
        }
        return !quoted;
    }

    private List<String> parse(String record) {
        List<String> values = new ArrayList<>();
        StringBuilder value = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < record.length(); i++) {
            char current = record.charAt(i);
            if (quoted) {
                if (current == '"') {
                    if (i + 1 < record.length() && record.charAt(i + 1) == '"') {
                        value.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    value.append(current);
                }
            } else if (current == ',') {
                values.add(value.toString());
                value.setLength(0);
            } else if (current == '"' && value.isEmpty()) {
                quoted = true;
            } else {
                value.append(current);
            }
        }
        values.add(value.toString());
        return values;
    }
}
