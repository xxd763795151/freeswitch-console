package io.github.xxd763795151.fsconsole.system.audit;

/**
 * 当前线程正在审计的操作上下文，供业务代码补充信息。
 */
public final class AuditContext {

    private static final ThreadLocal<Entry> CURRENT = new ThreadLocal<>();

    private AuditContext() {
    }

    static Entry begin() {
        Entry entry = new Entry();
        CURRENT.set(entry);
        return entry;
    }

    static void end() {
        CURRENT.remove();
    }

    public static void nodeId(Long nodeId) {
        Entry e = CURRENT.get();
        if (e != null) {
            e.nodeId = nodeId;
        }
    }

    public static void target(String target) {
        Entry e = CURRENT.get();
        if (e != null) {
            e.target = target;
        }
    }

    public static void detail(String detail) {
        Entry e = CURRENT.get();
        if (e != null) {
            e.detail = detail;
        }
    }

    public static void result(String result) {
        Entry e = CURRENT.get();
        if (e != null) {
            e.result = result;
        }
    }

    static final class Entry {
        Long nodeId;
        String target;
        String detail;
        String result;
    }
}
