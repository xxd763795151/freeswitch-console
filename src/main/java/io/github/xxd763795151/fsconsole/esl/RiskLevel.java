package io.github.xxd763795151.fsconsole.esl;

public enum RiskLevel {
    READ("只读查询"),
    CHANGE("一般状态变更"),
    HIGH("高风险状态变更"),
    FORBIDDEN("禁止执行");

    private final String label;

    RiskLevel(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public boolean requiresConfirm() {
        return this == CHANGE || this == HIGH;
    }
}
