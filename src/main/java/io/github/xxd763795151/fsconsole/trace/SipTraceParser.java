package io.github.xxd763795151.fsconsole.trace;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 从 ESL 日志中解析 sofia siptrace 输出（日志记录本身也可能是 CONSOLE 级别）：
 * <pre>
 * recv 420 bytes from udp/[192.168.1.20]:5060 at 12:13:14.151627:
 *    ------------------------------------------------------------------------
 *    REGISTER sip:192.168.1.5 SIP/2.0
 *    ...
 *    ------------------------------------------------------------------------
 * </pre>
 * 按行状态机解析：同一条消息可能以一行一个日志事件（行内容与换行甚至分开发送）或整块一个事件到达，
 * 先按换行重组再逐行处理；与跟踪无关的日志行被忽略。消息未结束时出现新的头行（多个 Profile 的输出交错、
 * 日志被丢弃）则检查前一条是否已收齐。兼容无缩进、无尾部分隔行的输出，按 SIP 头部和 Content-Length
 * 判断完整性；无法确认收齐的消息仍标记不完整。非线程安全，由单一日志线程调用。
 */
final class SipTraceParser {

    /** 头行：方向、字节数、传输、对端地址（IPv6 在方括号内）、端口、时间。 */
    static final Pattern HEADER = Pattern.compile(
            "^(recv|send) (\\d+) bytes (?:from|to) ([A-Za-z0-9]+)/\\[([^\\]]*)]:(\\d+)\\S* at (\\d{1,2}:\\d{2}:\\d{2}(?:\\.\\d+)?):?\\s*$");
    private static final Pattern SEPARATOR = Pattern.compile("^\\s*-{20,}\\s*$");
    private static final Pattern START_LINE = Pattern.compile("^(?:[A-Za-z]+ \\S+ SIP/2\\.0|SIP/2\\.0 \\d{3}(?: .*)?)$");
    private static final Pattern SIP_HEADER = Pattern.compile("^([!#$%&'*+.^_`|~0-9A-Za-z-]+)\\s*:(.*)$");
    private static final Pattern LOG_LINE = Pattern.compile(
            "^(?:\\d{4}-\\d{2}-\\d{2}[ T]|\\[(?:CONSOLE|ALERT|CRIT|ERR|ERROR|WARNING|NOTICE|INFO|DEBUG)]"
                    + "|[\\w./\\\\-]+\\.(?:c|cc|cpp|h):\\d+\\b).*");
    /** 单行最大长度（sofia 本身限制 2047），超出的未结束行视为异常输出丢弃。 */
    private static final int MAX_PARTIAL = 8192;

    /**
     * 一条已切分出的跟踪块。
     *
     * @param lines      消息行（带缩进的输出已去掉 3 个空格的日志缩进）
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
        Boolean indented;
        boolean headersComplete;
        boolean malformed;
        boolean hasHeader;
        boolean lastHeaderIsLength;
        Long contentLength;
        long bodyLfBytes;
        long bodyCrLfBytes;
        boolean hasBody;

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

        /** 跟踪输出可能把原始 CRLF 规范成 LF；最后一行也可能原本没有行结束符。 */
        boolean completeByLength() {
            if (indented == null || !headersComplete || malformed || contentLength == null) {
                return false;
            }
            if (!hasBody) {
                return contentLength == 0;
            }
            return contentLength == bodyLfBytes || contentLength == bodyCrLfBytes
                    || contentLength == bodyLfBytes - 1 || contentLength == bodyCrLfBytes - 2;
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

    /** 缺少尾部分隔行时按 SIP 长度判断是否收齐，不能确认的消息标记不完整。 */
    List<Block> flushStale(Instant idleCutoff) {
        if (current != null && current.lastLineAt.isBefore(idleCutoff)) {
            boolean complete = partial.isEmpty() && current.completeByLength();
            partial.setLength(0);
            return List.of(finish(!complete));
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
                out.add(finish(!current.completeByLength()));
            }
            current = new Pending(m, at);
            state = State.HEADER;
            return;
        }
        if (current == null) {
            return;
        }
        if (SEPARATOR.matcher(line).matches()) {
            current.lastLineAt = at;
            if (state == State.HEADER) {
                state = State.BODY;
            } else {
                out.add(finish(false));
            }
            return;
        }
        Pending p = current;
        boolean padded = line.startsWith("   ");
        String content = padded ? line.substring(3) : line;
        if (p.indented == null) {
            // 用 SIP 起始行识别正文，而不是把无缩进的真实报文误认为普通日志。
            if (!START_LINE.matcher(content).matches()) {
                return;
            }
            p.indented = padded;
        } else {
            if (p.indented && !padded) {
                return;
            }
            content = p.indented ? content : line;
            if (LOG_LINE.matcher(content).matches()) {
                return;
            }
            inspectContent(p, content);
        }
        p.lastLineAt = at;
        state = State.BODY;
        add(content);
        // 无正文的报文在头部结束时即可确认收齐，无须等待尾部分隔行。
        // 有正文的报文等边界或空闲超时再检查长度，避免把正文中途的换行误当成结束。
        if (p.headersComplete && p.contentLength != null && p.contentLength == 0 && p.completeByLength()) {
            out.add(finish(false));
        }
    }

    private static void inspectContent(Pending p, String line) {
        if (p.headersComplete) {
            int bytes = line.getBytes(StandardCharsets.UTF_8).length;
            p.bodyLfBytes += bytes + 1L;
            p.bodyCrLfBytes += bytes + 2L;
            p.hasBody = true;
            return;
        }
        if (line.isEmpty()) {
            p.headersComplete = true;
            return;
        }
        // SIP 头部允许折行，但 Content-Length 的非空续行无法可靠用于定界。
        if ((line.startsWith(" ") || line.startsWith("\t")) && p.hasHeader) {
            p.malformed |= p.lastHeaderIsLength && !line.isBlank();
            return;
        }
        Matcher header = SIP_HEADER.matcher(line);
        if (!header.matches()) {
            p.malformed = true;
            return;
        }
        p.hasHeader = true;
        p.lastHeaderIsLength = "content-length".equalsIgnoreCase(header.group(1)) || "l".equalsIgnoreCase(header.group(1));
        if (p.lastHeaderIsLength) {
            String value = header.group(2).trim();
            try {
                if (value.isEmpty() || !value.chars().allMatch(c -> c >= '0' && c <= '9')) {
                    p.malformed = true;
                    return;
                }
                long length = Long.parseLong(value);
                if (p.contentLength != null && p.contentLength != length) {
                    p.malformed = true;
                }
                p.contentLength = length;
            } catch (NumberFormatException ex) {
                p.malformed = true;
            }
        }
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
        incomplete |= p.indented == null || p.malformed || (p.contentLength != null && !p.completeByLength());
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
