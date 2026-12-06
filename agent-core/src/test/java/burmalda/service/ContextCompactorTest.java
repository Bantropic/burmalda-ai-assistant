package burmalda.service;

import burmalda.llm.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ContextCompactorTest {
    @Test void foldsLongTextInPartsWithoutLosingCharacters() throws Exception {
        var gateway = mock(LlmGatewayClient.class);
        var compactor = new ContextCompactor(gateway, "model", "summarize", 100, 10);
        var context = new ConversationContext();
        String text = "abc😀def0123456";
        context.history.addAll(List.of(new LlmMessage("user", text), new LlmMessage("assistant", "ok"),
                new LlmMessage("user", "recent"), new LlmMessage("assistant", "yes"), new LlmMessage("user", "active")));
        var json = new ObjectMapper();
        var pieces = new StringBuilder();
        when(gateway.countTokens(any())).thenAnswer(inv -> {
            LlmRequest req = inv.getArgument(0);
            if (!req.messages().get(0).content().equals("summarize"))
                return req.messages().stream().anyMatch(m -> text.equals(m.content())) ? 120L : 60L;
            var history = json.readTree(req.messages().get(1).content()).get("history");
            return history.size() == 1 && history.get(0).get("content").asText().length() <= 5 ? 80L : 120L;
        });
        when(gateway.complete(any())).thenAnswer(inv -> {
            LlmRequest req = inv.getArgument(0);
            assertTrue(gateway.countTokens(req) <= 100);
            pieces.append(json.readTree(req.messages().get(1).content()).at("/history/0/content").asText());
            return new LlmResponse(List.of(new LlmResponse.Choice(
                    new LlmResponse.AssistantMessage("assistant", "facts"), "stop")));
        });
        compactor.prepare(context, 4, "system", List.of());
        assertEquals(text, pieces.toString());
        assertEquals(1, context.summarizedMessageCount);
        assertEquals(text, context.history.get(0).content());
    }

    @Test void refusesIndivisibleOversizedToolsAndKeepsCursor() {
        var gateway = mock(LlmGatewayClient.class);
        var compactor = new ContextCompactor(gateway, "model", "summarize", 100, 10);
        var context = new ConversationContext();
        context.summary = "previous";
        context.summarizedMessageCount = 1;
        context.history.addAll(List.of(new LlmMessage("user", "old"), new LlmMessage("assistant", null,
                List.of(new ToolCall("id", "function", new ToolCall.Function("inspect", "{}"))), null),
                new LlmMessage("tool", "large", null, "id"), new LlmMessage("assistant", "done"),
                new LlmMessage("user", "active")));
        when(gateway.countTokens(any())).thenReturn(120L, 30L, 120L);
        assertThrows(ContextWindowExceededException.class, () -> compactor.prepare(context, 4, "system", List.of()));
        verify(gateway, never()).complete(any());
        assertEquals("previous", context.summary);
        assertEquals(1, context.summarizedMessageCount);
    }

    @Test void splitsHistoryAtSafeBoundariesAndCarriesSummaryBetweenChunks() throws Exception {
        var gateway = mock(LlmGatewayClient.class);
        var compactor = new ContextCompactor(gateway, "model", "summarize", 100, 10);
        var context = new ConversationContext();
        var call = new ToolCall("id", "function", new ToolCall.Function("inspect", "{}"));
        context.history.addAll(List.of(new LlmMessage("user", "old"),
                new LlmMessage("assistant", null, List.of(call), null),
                new LlmMessage("tool", "result", null, "id"), new LlmMessage("assistant", "old answer"),
                new LlmMessage("user", "recent"), new LlmMessage("assistant", "recent answer"),
                new LlmMessage("user", "active")));
        var json = new ObjectMapper();
        var seen = new ArrayList<LlmMessage>();
        when(gateway.countTokens(any())).thenAnswer(inv -> {
            LlmRequest req = inv.getArgument(0);
            if (req.messages().get(0).content().equals("summarize"))
                return json.readTree(req.messages().get(1).content()).get("history").size() * 45L;
            return req.messages().stream().anyMatch(m -> "old answer".equals(m.content())) ? 120L : 60L;
        });
        when(gateway.complete(any())).thenAnswer(inv -> {
            LlmRequest req = inv.getArgument(0);
            assertTrue(gateway.countTokens(req) <= 100);
            var data = json.readTree(req.messages().get(1).content());
            if (seen.isEmpty()) assertTrue(data.get("previousSummary").isNull());
            else assertEquals("covered " + seen.size(), data.get("previousSummary").asText());
            var chunk = List.of(json.treeToValue(data.get("history"), LlmMessage[].class));
            if (chunk.stream().anyMatch(m -> m.toolCalls() != null || m.toolCallId() != null))
                assertEquals(context.history.subList(1, 3), chunk);
            seen.addAll(chunk);
            return new LlmResponse(List.of(new LlmResponse.Choice(
                    new LlmResponse.AssistantMessage("assistant", "covered " + seen.size()), "stop")));
        });
        var request = compactor.prepare(context, 6, "system", List.of());
        assertEquals(context.history.subList(0, 4), seen);
        assertEquals(4, context.summarizedMessageCount);
        assertEquals("covered 4", context.summary);
        assertEquals(context.history.subList(4, 7), request.messages().subList(2, 5));
        assertEquals(7, context.history.size());
    }
}
