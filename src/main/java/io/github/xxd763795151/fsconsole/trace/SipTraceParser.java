package io.github.xxd763795151.fsconsole.trace;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 从 FreeSWITCH DEBUG 日志中解析 sofia siptrace 输出（sofia-sip tport_log_msg 格式）：
 * <pre>
 * recv 420 bytes from udp/[192.168.1.20]:5060 at 12:13:14.151627:
 *    ------------------------------------------------------------------------
 *    REGISTER sip:192.168.1.5 SIP/2.0
 *    ...
 *    ------------------------------------------------------------------------
 * </pre>
 * 按行状态机解析：同一条消息可能以一行一个日志事件（行内容与换行甚至分开发送）或整块一个事件到达，
 * 先按换行重组再逐行处理；与跟踪无关的日志行被忽略。消息未结束时出现新的头行（多个 Profile 的输出交错、
 * 日志被丢弃）则前一条标记为不完整。非线程安全，由单一日志线程调用。
 */
final class SipTraceParser {

    /** 头行：方向、字节数、传输、对端地址（IPv6 在方括号内）、端口、时间。 */
    static final Pattern HEADER = Pattern.compile(
            "^(recv|send) (\\d+) bytes (?:from|to) ([A-Za-z0-9]+)/\\[([^\\]]*)]:(\\d+)\\S* at (\\d{1,2}:\\d{2}:\\d{2}(?:\\.\\d+)?):?\\s*$");
    private static final Pattern SEPARATOR = Pattern.compile("^\\s*-{20,}\\s*$");
    /** 单行最大长度（sofia 本身限制 2047），超出的未结束行视为异常输出丢弃。 */
    private static final int MAX_PARTIAL = 8192;

    /**
     * 一条已切分出的跟踪块。
     *
     * @param lines      消息行（已去掉 3 个空格的缩进）
     * @param incomplete 消息不完整（被打断、超时未结束或日志被丢弃）
     * @param truncated  超过保留字符上限被截断
     */
    record Block(Instant receivedAt, boolean send, int bytes, String transport, String remoteAddress, int remotePort,
                 String logTime, List<String> lines, boolean incomplete, boolean truncated) {
    }

    private enum State { IDLE, HEADER, BODY }

    private final int maxChars;
    private final StringBuilder partial = new StringBuilder();
    private State state = State.IDLE;
    private Pending current;

    SipTraceParser(int maxChars) {
        this.maxChars = maxChars;
    }

    private static final class Pending {
        final Instant receivedAt;
        final boolean send;
        final int bytes;
        final String transport;
        final String remoteAddress;
        final int remotePort;
        final String logTime;
        final List<String> lines = new ArrayList<>();
        int chars;
        boolean truncated;
        Instant lastLineAt;

        Pending(Matcher m, Instant at) {
            receivedAt = at;
            lastLineAt = at;
            send = "send".equals(m.group(1));
            bytes = parseInt(m.group(2));
            transport = m.group(3).toLowerCase(java.util.Locale.ROOT);
            remoteAddress = m.group(4);
            remotePort = parseInt(m.group(5));
            logTime = m.group(6);
        }
    }

    /**
     * 处理一个日志事件的文本。
     *
     * @return 本次完成的跟踪块（通常为空或一条）
     */
    List<Block> accept(String text, Instant at) {
        List<Block> out = new ArrayList<>(1);
        if (text == null || text.isEmpty()) {
            return out;
        }
        int start = 0;
        while (start <= text.length()) {
            int nl = text.indexOf('\n', start);
            if (nl < 0) {
                // 未结束的行：等待后续事件中的换行
                partial.append(text, start, text.length());
                if (partial.length() > MAX_PARTIAL) {
                    partial.setLength(0);
                    if (current != null) {
                        out.add(finish(true));
                    }
                }
                break;
            }
            partial.append(text, start, nl);
            String line = partial.toString();
            partial.setLength(0);
            line(stripCr(line), at, out);
            start = nl + 1;
        }
        return out;
    }

    /** 超过 idleCutoff 仍未结束的消息按不完整输出（例如日志被丢弃导致结束分隔行缺失）。 */
    List<Block> flushStale(Instant idleCutoff) {
        if (current != null && current.lastLineAt.isBefore(idleCutoff)) {
            partial.setLength(0);
            return List.of(finish(true));
        }
        return List.of();
    }

    /** 连接中断或日志被丢弃：当前消息不完整。 */
    List<Block> interrupt() {
        partial.setLength(0);
        return current == null ? List.of() : List.of(finish(true));
    }

    private void line(String line, Instant at, List<Block> out) {
        Matcher m = HEADER.matcher(line);
        if (m.matches()) {
            if (current != null) {
                out.add(finish(true));
            }
            current = new Pending(m, at);
            state = State.HEADER;
            return;
        }
        if (current == null) {
            return;
        }
        current.lastLineAt = at;
        if (SEPARATOR.matcher(line).matches()) {
            if (state == State.HEADER) {
                state = State.BODY;
            } else {
                out.add(finish(false));
            }
            return;
        }
        if (!line.startsWith("   ")) {
            // sofia 输出的消息行（含空行）均有 3 个空格缩进；无缩进的是其他线程交错输出的普通日志
            return;
        }
        state = State.BODY;
        add(line.substring(3));
    }

    private void add(String line) {
        Pending p = current;
        if (p.truncated) {
            return;
        }
        if (p.chars + line.length() + 1 > maxChars) {
            int room = Math.max(0, maxChars - p.chars);
            if (room > 0) {
                p.lines.add(line.substring(0, Math.min(room, line.length())));
            }
            p.truncated = true;
            return;
        }
        p.lines.add(line);
        p.chars += line.length() + 1;
    }

    private Block finish(boolean incomplete) {
        Pending p = current;
        current = null;
        state = State.IDLE;
        // sofia 自身截断超长消息时输出 "*** message truncated at N ***"
        boolean truncated = p.truncated || p.lines.stream().anyMatch(l -> l.startsWith("*** message truncated"));
        return new Block(p.receivedAt, p.send, p.bytes, p.transport, p.remoteAddress, p.remotePort, p.logTime,
                List.copyOf(p.lines), incomplete, truncated);
    }

    private static String stripCr(String line) {
        return line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
