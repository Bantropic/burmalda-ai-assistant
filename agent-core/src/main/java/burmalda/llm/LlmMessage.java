package burmalda.llm;

import com.fasterxml.jackson.annotation.*;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record LlmMessage(String role, String content,
        @JsonProperty("tool_calls") List<ToolCall> toolCalls,
        @JsonProperty("tool_call_id") String toolCallId) {
    public LlmMessage(String role, String content) { this(role, content, null, null); }
    public LlmMessage { if (toolCalls != null) toolCalls = List.copyOf(toolCalls); }
}
