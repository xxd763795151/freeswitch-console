package io.github.xxd763795151.fsconsole.alarm;

/** 告警级别（rank 越大越严重）。 */
public enum AlarmSeverity {
    INFO("提示", 1),
    WARNING("警告", 2),
    CRITICAL("严重", 3);

    private final String label;
    private final int rank;

    AlarmSeverity(String label, int rank) {
        this.label = label;
        this.rank = rank;
    }

    public String label() {
        return label;
    }

    public int rank() {
        return rank;
    }

    public static int rankOf(String name) {
        try {
            return valueOf(name).rank;
        } catch (IllegalArgumentException | NullPointerException e) {
            return 0;
        }
    }
}
