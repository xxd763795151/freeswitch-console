package io.github.xxd763795151.fsconsole.esl;

import io.github.xxd763795151.esl.command.ApiResponse;
import io.github.xxd763795151.esl.command.EslCommand;
import io.github.xxd763795151.esl.protocol.EslMessage;

import java.util.concurrent.CompletableFuture;

/**
 * 调度中心下发命令所用的传输层，由 {@link NodeConnectionManager} 实现（测试中可替换）。
 */
public interface EslTransport {

    /** 节点是否存在会话（启用且已建立连接对象）。 */
    boolean hasSession(long nodeId);

    boolean isReady(long nodeId);

    /** 节点当前状态描述，用于错误提示。 */
    String describeState(long nodeId);

    CompletableFuture<ApiResponse> api(long nodeId, String commandLine);

    CompletableFuture<EslMessage> send(long nodeId, EslCommand command);
}
