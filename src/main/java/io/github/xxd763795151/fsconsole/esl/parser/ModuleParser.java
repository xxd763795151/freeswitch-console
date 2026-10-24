package io.github.xxd763795151.fsconsole.esl.parser;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 解析 show modules as json：按模块（ikey）聚合接口。
 */
public final class ModuleParser {

    private ModuleParser() {
    }

    public record ModuleInfo(String name, String filename, List<String> types, int interfaceCount,
                             List<String> interfaces) {
    }

    public static List<ModuleInfo> parse(String json) {
        Map<String, Acc> modules = new TreeMap<>();
        for (Map<String, String> row : JsonParser.rows(json)) {
            String key = row.getOrDefault("ikey", "");
            if (key.isEmpty()) {
                continue;
            }
            Acc acc = modules.computeIfAbsent(key, k -> new Acc(row.getOrDefault("filename", "")));
            acc.types.add(row.getOrDefault("type", ""));
            acc.interfaces.add(row.getOrDefault("type", "") + ":" + row.getOrDefault("name", ""));
        }
        List<ModuleInfo> result = new ArrayList<>();
        modules.forEach((name, acc) -> result.add(new ModuleInfo(name, acc.filename, List.copyOf(acc.types),
                acc.interfaces.size(), List.copyOf(acc.interfaces))));
        return result;
    }

    private static final class Acc {
        final String filename;
        final TreeSet<String> types = new TreeSet<>();
        final TreeSet<String> interfaces = new TreeSet<>();

        Acc(String filename) {
            this.filename = filename;
        }
    }
}
