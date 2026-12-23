package io.mdmbox.records.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Единая нормализация attributes перед записью: отсутствие необязательного
 * значения и явный null означают одно и то же — ключ не сохраняется.
 */
public final class RecordAttributesNormalizer {

    private RecordAttributesNormalizer() {}

    public static Map<String, Object> normalize(Map<String, Object> attributes) {
        if (attributes == null) {
            return null;
        }
        return normalizeMap(attributes);
    }

    private static Map<String, Object> normalizeMap(Map<?, ?> source) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            Object value = normalizeValue(entry.getValue());
            if (value != null) {
                result.put(String.valueOf(entry.getKey()), value);
            }
        }
        return result;
    }

    private static Object normalizeValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            return normalizeMap(map);
        }
        if (value instanceof List<?> list) {
            List<Object> result = new ArrayList<>();
            for (Object item : list) {
                result.add(normalizeValue(item));
            }
            return result;
        }
        return value;
    }
}
