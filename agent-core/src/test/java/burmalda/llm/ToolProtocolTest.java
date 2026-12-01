package burmalda.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ToolProtocolTest {
    private final ObjectMapper json = new ObjectMapper();
    private final ToolCall call = new ToolCall("c1", "function", new ToolCall.Function("load_skill", "{}"));

    @Test void serializesCallAndResultWithMatchingIds() throws Exception {
        var messages = List.of(new LlmMessage("assistant", null, List.of(call), null),
                new LlmMessage("tool", "instruction", null, "c1"));
        var tree = json.readTree(json.writeValueAsString(new LlmRequest("model", messages, false)));
        assertEquals("c1", tree.at("/messages/0/tool_calls/0/id").asText());
        assertEquals("{}", tree.at("/messages/0/tool_calls/0/function/arguments").asText());
        assertEquals("c1", tree.at("/messages/1/tool_call_id").asText());
        assertFalse(tree.at("/messages/1").has("tool_calls"));
    }

    @Test void validatesToolCallsRegardlessOfAccompanyingText() {
        for (String content : new String[]{null, "", "I will load a skill"}) {
            var message = new LlmResponse.AssistantMessage("assistant", content, List.of(call));
            assertTrue(LlmGatewayClient.validChoice(new LlmResponse.Choice(message, "tool_calls")));
            assertTrue(LlmGatewayClient.validChoice(new LlmResponse.Choice(message, "stop")));
            assertFalse(LlmGatewayClient.validChoice(new LlmResponse.Choice(message, "length")));
        }
        var duplicate = new LlmResponse.AssistantMessage("assistant", null, List.of(call, call));
        assertFalse(LlmGatewayClient.validChoice(new LlmResponse.Choice(duplicate, "tool_calls")));
        var empty = new LlmResponse.AssistantMessage("assistant", null, List.of());
        assertFalse(LlmGatewayClient.validChoice(new LlmResponse.Choice(empty, "stop")));
    }
}
