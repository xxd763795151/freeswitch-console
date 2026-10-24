package io.github.xxd763795151.fsconsole.esl.parser;

import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 解析 "show ... as json" 与 "uuid_dump ... json" 输出。
 */
public final class JsonParser {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final TypeReference<LinkedHashMap<String, Object>> MAP = new TypeReference<>() {
    };

    private JsonParser() {
    }

    /** {"row_count":N,"rows":[...]}，0 行时 FreeSWITCH 只返回 {"row_count":0}。 */
    public static List<Map<String, String>> rows(String text) {
        Map<String, Object> root = object(text);
        Object rows = root.get("rows");
        List<Map<String, String>> result = new ArrayList<>();
        if (rows instanceof List<?> list) {
            for (Object row : list) {
                if (row instanceof Map<?, ?> map) {
                    Map<String, String> r = new LinkedHashMap<>();
                    map.forEach((k, v) -> r.put(String.valueOf(k), v == null ? "" : String.valueOf(v)));
                    result.add(r);
                }
            }
        }
        return result;
    }

    public static Map<String, Object> object(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("空结果");
        }
        try {
            return MAPPER.readValue(text.trim(), MAP);
        } catch (JacksonException e) {
            throw new IllegalArgumentException("无法解析 JSON 结果: " + e.getOriginalMessage(), e);
        }
    }

    public static Map<String, String> flatObject(String text) {
        Map<String, String> result = new LinkedHashMap<>();
        object(text).forEach((k, v) -> result.put(k, v == null ? "" : String.valueOf(v)));
        return result;
    }
}
