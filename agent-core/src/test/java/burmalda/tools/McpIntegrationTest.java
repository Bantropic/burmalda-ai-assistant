package burmalda.tools;

import burmalda.llm.LlmGatewayClient;
import burmalda.llm.LlmMessage;
import burmalda.llm.LlmRequest;
import burmalda.llm.LlmResponse;
import burmalda.llm.ToolCall;
import burmalda.observability.AgentTelemetry;
import burmalda.service.AgentRunner;
import burmalda.skills.SkillRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.opentelemetry.api.OpenTelemetry;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class McpIntegrationTest {
    private static final String BASE_URL = "http://mcp-service.test";

    @Test
    void discoversToolAndReturnsItsResultToTheModel() throws Exception {
        var builder = RestClient.builder().baseUrl(BASE_URL);
        var mcpServer = MockRestServiceServer.bindTo(builder).build();
        var restClient = builder.build();
        mcpServer.expect(requestTo(BASE_URL + "/tools")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [{"type":"function","function":{"name":"find_book","description":"Find a book",
                        "parameters":{"type":"object","properties":{"title":{"type":"string"}}}}}]
                        """, MediaType.APPLICATION_JSON));
        mcpServer.expect(requestTo(BASE_URL + "/tools/call")).andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.name").value("find_book"))
                .andExpect(jsonPath("$.arguments").value("{\"title\":\"Java\"}"))
                .andRespond(withSuccess("{\"result\":\"Found Java\"}", MediaType.APPLICATION_JSON));

        var gateway = mock(LlmGatewayClient.class);
        var toolCall = new ToolCall("mcp-call-1", "function",
                new ToolCall.Function("find_book", "{\"title\":\"Java\"}"));
        when(gateway.complete(any())).thenReturn(
                answer(new LlmResponse.AssistantMessage("assistant", null, List.of(toolCall)), "tool_calls"),
                answer(new LlmResponse.AssistantMessage("assistant", "Book found"), "stop"));

        var runner = runner(gateway, new McpServiceClient(restClient, restClient));
        assertEquals("Book found", runner.run(new ArrayList<>(List.of(new LlmMessage("user", "Find Java")))));

        var requests = ArgumentCaptor.forClass(LlmRequest.class);
        verify(gateway, times(2)).complete(requests.capture());
        var firstRequest = requests.getAllValues().get(0);
        assertEquals(List.of("load_skill", "find_book"),
                firstRequest.tools().stream().map(tool -> tool.function().name()).toList());
        assertEquals("string", firstRequest.tools().get(1).function().parameters()
                .at("/properties/title/type").asText());
        assertEquals(new LlmMessage("tool", "Found Java", null, "mcp-call-1"),
                requests.getValue().messages().get(3));
        mcpServer.verify();
    }

    @Test
    void keepsBuiltInToolsWhenMcpDiscoveryFails() throws Exception {
        var builder = RestClient.builder().baseUrl(BASE_URL);
        var mcpServer = MockRestServiceServer.bindTo(builder).build();
        var restClient = builder.build();
        mcpServer.expect(requestTo(BASE_URL + "/tools")).andRespond(withServiceUnavailable());

        var gateway = mock(LlmGatewayClient.class);
        when(gateway.complete(any())).thenReturn(
                answer(new LlmResponse.AssistantMessage("assistant", "Still here"), "stop"));

        var runner = runner(gateway, new McpServiceClient(restClient, restClient));
        assertEquals("Still here", runner.run(new ArrayList<>(List.of(new LlmMessage("user", "Hello")))));
        verify(gateway).complete(argThat(request -> request.tools().size() == 1
                && request.tools().get(0).function().name().equals("load_skill")));
        mcpServer.verify();
    }

    private static AgentRunner runner(LlmGatewayClient gateway, McpServiceClient mcp) throws Exception {
        var json = new ObjectMapper();
        var telemetry = new AgentTelemetry(OpenTelemetry.noop(), json, 262144);
        var skills = new SkillRegistry();
        var tools = new ToolRegistry(List.of(new LoadSkillTool(skills)), json, telemetry, mcp);
        return new AgentRunner(gateway, tools, skills, "burmalda", 2, 4, 16384, 1500, 900);
    }

    private static LlmResponse answer(LlmResponse.AssistantMessage message, String finishReason) {
        return new LlmResponse(List.of(new LlmResponse.Choice(message, finishReason)));
    }
}
