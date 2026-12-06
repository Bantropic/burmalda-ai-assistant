package burmalda.controller;

import burmalda.service.SessionService;
import burmalda.llm.*;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import static org.mockito.Mockito.*;
import static org.springframework.http.HttpStatus.BAD_GATEWAY;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;
import java.util.List;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class SessionApiTest {
    private static burmalda.observability.AgentTelemetry telemetry() {
        return new burmalda.observability.AgentTelemetry(io.opentelemetry.api.OpenTelemetry.noop(),
                new ObjectMapper(), 262144);
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @MockitoBean LlmGatewayClient gateway;

    private static LlmResponse answer() {
        return new LlmResponse(List.of(new LlmResponse.Choice(
                new LlmResponse.AssistantMessage("assistant", "Привет от модели"), "stop")));
    }

    @BeforeEach void setupGateway() {
        when(gateway.complete(any())).thenReturn(answer());
    }


    private String createSession() throws Exception {
        var response = mvc.perform(post("/sessions"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.title").isString())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(response).get("id").asText();
    }

    @Test void rejectsOversizeInputAndKeepsLastSuccessfulContext() throws Exception {
        when(gateway.countTokens(any())).thenReturn(13984L, 13985L, 13985L, 12L);
        var path = "/sessions/" + createSession() + "/messages";
        for (String text : List.of("First", "Too long", "Next")) {
            mvc.perform(post(path).contentType("application/json")
                    .content(json.writeValueAsString(java.util.Map.of("content", text))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.content").value(text.equals("Too long")
                            ? "Контекст переполнен" : "Привет от модели"));
        }
        var requests = org.mockito.ArgumentCaptor.forClass(LlmRequest.class);
        verify(gateway, times(2)).complete(requests.capture());
        var next = requests.getValue();
        assertEquals(1500, next.maxTokens().intValue());
        assertEquals(List.of("First", "Привет от модели", "Next"),
                next.messages().stream().skip(1).map(LlmMessage::content).toList());
        mvc.perform(get(path)).andExpect(jsonPath("$.length()").value(6))
                .andExpect(jsonPath("$[3].content").value("Контекст переполнен"));
    }

    @Test void rechecksBudgetAfterToolResults() throws Exception {
        when(gateway.countTokens(any())).thenReturn(30L, 14000L);
        when(gateway.complete(any())).thenReturn(calls());
        var path = "/sessions/" + createSession() + "/messages";
        mvc.perform(post(path).contentType("application/json").content("{\"content\":\"Quiz\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content").value("Контекст переполнен"));
        var counted = org.mockito.ArgumentCaptor.forClass(LlmRequest.class);
        verify(gateway, times(2)).countTokens(counted.capture());
        assertEquals(2L, counted.getValue().messages().stream().filter(m -> m.role().equals("tool")).count());
        verify(gateway).complete(counted.getAllValues().get(0));
        verify(gateway, times(1)).complete(any());
    }

    @Test void retriesFailedSummaryAndKeepsFullVisibleHistory() throws Exception {
        var path = "/sessions/" + createSession() + "/messages";
        // Full old conversation exceeds the budget once a third user message is present.
        when(gateway.countTokens(any())).thenAnswer(invocation -> {
            LlmRequest req = invocation.getArgument(0);
            return req.tools().isEmpty() ? 50L : req.messages().size() >= 6 ? 15000L : 100L;
        });
        var summaries = new java.util.concurrent.atomic.AtomicInteger();
        when(gateway.complete(any())).thenAnswer(invocation -> {
            LlmRequest req = invocation.getArgument(0);
            if (!req.tools().isEmpty()) return answer();
            var data = json.readTree(req.messages().get(1).content());
            assertEquals("First", data.at("/history/0/content").asText());
            assertTrue(data.path("previousSummary").isNull());
            if (summaries.getAndIncrement() == 0) throw new ResponseStatusException(BAD_GATEWAY, "Unavailable");
            return new LlmResponse(List.of(new LlmResponse.Choice(
                    new LlmResponse.AssistantMessage("assistant", "Saved facts"), "stop")));
        });
        for (String text : List.of("First", "Second"))
            mvc.perform(post(path).contentType("application/json")
                    .content(json.writeValueAsString(java.util.Map.of("content", text)))).andExpect(status().isOk());
        var third = "{\"content\":\"Third\"}";
        mvc.perform(post(path).contentType("application/json").content(third)).andExpect(status().isBadGateway());
        mvc.perform(get(path)).andExpect(jsonPath("$.length()").value(4));
        mvc.perform(post(path).contentType("application/json").content(third)).andExpect(status().isOk());
        mvc.perform(get(path)).andExpect(jsonPath("$.length()").value(6))
                .andExpect(jsonPath("$[0].content").value("First"));
        doReturn(100L).when(gateway).countTokens(any());
        mvc.perform(post(path).contentType("application/json").content("{\"content\":\"Next\"}")).andExpect(status().isOk());
        var sent = org.mockito.ArgumentCaptor.forClass(LlmRequest.class);
        verify(gateway, atLeastOnce()).complete(sent.capture());
        var last = sent.getValue().messages();
        assertTrue(last.get(1).content().contains("Saved facts"));
        assertEquals(List.of("Second", "Привет от модели", "Third", "Привет от модели", "Next"),
                last.stream().skip(2).map(LlmMessage::content).toList());
        assertEquals(2, summaries.get());
    }

    @Test void conversationAndIsolation() throws Exception {
        String path = "/sessions/" + createSession() + "/messages";
        String other = "/sessions/" + createSession() + "/messages";
        mvc.perform(post(path).contentType("application/json").content("{\"content\":\"Привет\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("assistant"))
                .andExpect(jsonPath("$.content").value("Привет от модели"))
                .andExpect(jsonPath("$.createdAt").isString());
        mvc.perform(get(path)).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].role").value("user"))
                .andExpect(jsonPath("$[1].role").value("assistant"));
        mvc.perform(get(other)).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/sessions")).andExpect(status().isOk()).andExpect(jsonPath("$").isArray());
    }

    @Test void errorsAndRecovery() throws Exception {
        String path = "/sessions/" + createSession() + "/messages";
        for (String body : List.of("", "{}", "null", "[]", "{", "{\"content\":1}",
                "{\"content\":\" \"}", "{content:'hello'}", "{\"content\":\"x\"} trailing")) {
            mvc.perform(post(path).contentType("application/json").content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").isString());
        }
        mvc.perform(get("/sessions/missing/messages")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Session not found"));
        when(gateway.complete(any()))
                .thenThrow(new ResponseStatusException(BAD_GATEWAY, "LLM gateway is unavailable"))
                .thenReturn(answer());
        mvc.perform(post(path).contentType("application/json").content("{\"content\":\"/error\"}"))
                .andExpect(status().isBadGateway()).andExpect(jsonPath("$.message").isString());
        mvc.perform(get(path)).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(post(path).contentType("application/json").content("{\"content\":\"Retry\"}"))
                .andExpect(status().isOk());
    }

    @Test void healthAndCors() throws Exception {
        mvc.perform(get("/healthz")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ok"));
        mvc.perform(options("/sessions").header("Origin", "http://localhost:3000")
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "Content-Type"))
                .andExpect(status().isOk()).andExpect(header().string("Access-Control-Allow-Origin", "*"));
    }

    @Test void concurrentMessages() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var blockingGateway = mock(LlmGatewayClient.class);
        when(blockingGateway.complete(any())).thenAnswer(invocation -> {
            entered.countDown();
            assertTrue(release.await(3, TimeUnit.SECONDS));
            return answer();
        });
        var service = new SessionService(new burmalda.service.AgentRunner(blockingGateway,
                new burmalda.tools.ToolRegistry(List.of(), json, telemetry()),
                new burmalda.skills.SkillRegistry(), "burmalda", 8, 16, 16384, 1500, 900), telemetry());
        String id = service.createSession().id();
        var pool = Executors.newSingleThreadExecutor();
        try {
            var first = pool.submit(() -> service.sendMessage(id, "Hello"));
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            var error = assertThrows(ResponseStatusException.class,
                    () -> service.sendMessage(id, "Concurrent"));
            assertEquals(409, error.getStatusCode().value());
            release.countDown();
            assertEquals("Привет от модели", first.get(3, TimeUnit.SECONDS).content());
            assertEquals(2, service.getMessages(id).size());
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test void sendsSessionHistoryBeforeCurrentMessage() throws Exception {
        String path = "/sessions/" + createSession() + "/messages";
        for (String content : List.of("First", "Second")) {
            mvc.perform(post(path).contentType("application/json")
                    .content(json.writeValueAsString(java.util.Map.of("content", content))))
                    .andExpect(status().isOk());
        }
        var requests = org.mockito.ArgumentCaptor.forClass(LlmRequest.class);
        verify(gateway, times(2)).complete(requests.capture());
        var systemPrompt = new org.springframework.core.io.ClassPathResource("prompts/AGENTS.md")
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8).strip();
        assertFalse(systemPrompt.isBlank());
        var systemMessage = new LlmMessage("system", systemPrompt + "\n\n" + new burmalda.skills.SkillRegistry().catalog());
        assertEquals(List.of(systemMessage, new LlmMessage("user", "First")),
                requests.getAllValues().get(0).messages());
        assertEquals(List.of(
                systemMessage,
                new LlmMessage("user", "First"),
                new LlmMessage("assistant", "Привет от модели"),
                new LlmMessage("user", "Second")), requests.getValue().messages());
        assertEquals("burmalda", requests.getValue().model());
        assertFalse(requests.getValue().stream());

        String otherPath = "/sessions/" + createSession() + "/messages";
        mvc.perform(post(otherPath).contentType("application/json")
                .content("{\"content\":\"Other chat\"}"))
                .andExpect(status().isOk());
        var allRequests = org.mockito.ArgumentCaptor.forClass(LlmRequest.class);
        verify(gateway, times(3)).complete(allRequests.capture());
        assertEquals(List.of(systemMessage, new LlmMessage("user", "Other chat")),
                allRequests.getValue().messages());
    }
    private static LlmResponse calls() {
        return new LlmResponse(List.of(new LlmResponse.Choice(
                new LlmResponse.AssistantMessage("assistant", "Загружу инструкцию", List.of(
                        new ToolCall("c1", "function", new ToolCall.Function("load_skill", "{\"id\":\"study-quiz\"}")),
                        new ToolCall("c2", "function", new ToolCall.Function("missing", "{}")))), "tool_calls")));
    }

    @Test void executesToolsAndKeepsContextAcrossTurns() throws Exception {
        when(gateway.complete(any())).thenReturn(calls(), answer(), answer());
        String path = "/sessions/" + createSession() + "/messages";
        for (String content : List.of("Quiz", "Next"))
            mvc.perform(post(path).contentType("application/json")
                    .content(json.writeValueAsString(java.util.Map.of("content", content))))
                    .andExpect(status().isOk());
        var requests = org.mockito.ArgumentCaptor.forClass(LlmRequest.class);
        verify(gateway, times(3)).complete(requests.capture());
        var afterTools = requests.getAllValues().get(1);
        assertEquals("load_skill", afterTools.tools().get(0).function().name());
        assertEquals("c1", afterTools.messages().get(3).toolCallId());
        assertTrue(afterTools.messages().get(3).content().contains("задавай по одному"));
        assertEquals("c2", afterTools.messages().get(4).toolCallId());
        assertTrue(afterTools.messages().get(4).content().contains("Unknown tool"));
        assertEquals(afterTools.messages(), requests.getValue().messages().subList(0, 5));
        mvc.perform(get(path)).andExpect(jsonPath("$.length()").value(4));
    }

    @Test void stopsLoopAndReleasesSessionAfterLimit() throws Exception {
        when(gateway.complete(any())).thenReturn(calls());
        String path = "/sessions/" + createSession() + "/messages";
        mvc.perform(post(path).contentType("application/json").content("{\"content\":\"Loop\"}"))
                .andExpect(status().isBadGateway());
        verify(gateway, times(9)).complete(any());
        mvc.perform(get(path)).andExpect(jsonPath("$.length()").value(0));
        when(gateway.complete(any())).thenReturn(answer());
        mvc.perform(post(path).contentType("application/json").content("{\"content\":\"Retry\"}"))
                .andExpect(status().isOk());
    }

}
