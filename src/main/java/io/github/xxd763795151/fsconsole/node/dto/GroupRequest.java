package io.github.xxd763795151.fsconsole.node.dto;

import java.util.List;

public record GroupRequest(String name, String description, List<Long> nodeIds) {
}
