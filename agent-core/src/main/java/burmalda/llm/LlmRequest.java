package burmalda.llm;

import burmalda.tools.ToolDefinition;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

public record LlmRequest(String model, List<LlmMessage> messages, boolean stream,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<ToolDefinition> tools,
        @JsonProperty("max_tokens") @JsonInclude(JsonInclude.Include.NON_NULL) Integer maxTokens) {
    public LlmRequest {
        messages = List.copyOf(messages);
        tools = List.copyOf(tools);
    }
    public LlmRequest(String model, List<LlmMessage> messages, boolean stream, List<ToolDefinition> tools) {
        this(model, messages, stream, tools, null);
    }

    public LlmRequest(String model, List<LlmMessage> messages, boolean stream) {
        this(model, messages, stream, List.of());
    }
}
