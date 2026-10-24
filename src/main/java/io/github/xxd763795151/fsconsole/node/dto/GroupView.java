package io.github.xxd763795151.fsconsole.node.dto;

import java.time.LocalDateTime;
import java.util.List;

public record GroupView(Long id, String name, String description, LocalDateTime createdAt, List<Long> nodeIds) {
}
