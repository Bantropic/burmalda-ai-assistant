package burmalda.llm;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record LlmResponse(List<Choice> choices) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Choice(AssistantMessage message, @JsonProperty("finish_reason") String finishReason) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AssistantMessage(String role, String content,
            @JsonProperty("tool_calls") List<ToolCall> toolCalls) {
        public AssistantMessage(String role, String content) { this(role, content, null); }
        public boolean hasToolCalls() { return toolCalls != null && !toolCalls.isEmpty(); }
    }
}
