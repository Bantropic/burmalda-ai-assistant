package burmalda.llm;

import burmalda.observability.*;

import burmalda.llm.*;
import burmalda.service.*;
import burmalda.skills.SkillRegistry;
import burmalda.tools.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.io.ByteArrayOutputStream;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import static org.mockito.Mockito.*;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import org.junit.jupiter.api.*;
import org.springframework.web.server.ResponseStatusException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class AgentTracingTest {
    private final ObjectMapper json = new ObjectMapper();
    private final InMemorySpanExporter exporter = InMemorySpanExporter.create();
    private OpenTelemetrySdk sdk;
    private AgentTelemetry telemetry;
    private HttpClient http;
    private final Queue<String> replies = new ConcurrentLinkedQueue<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private volatile int status = 200;
    private volatile boolean block;

    private static final String ANSWER = """
            {"model":"qwen","usage":{"total_tokens":42},"choices":[{"finish_reason":"stop",
            "message":{"role":"assistant","content":"Done","reasoning_content":"Some reasoning"}}]}
            """;

    @BeforeEach void start() throws Exception {
        sdk = OpenTelemetrySdk.builder().setTracerProvider(SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(exporter)).build()).build();
        telemetry = new AgentTelemetry(sdk, json, 262144);
        http = mock(HttpClient.class);
        when(http.send(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
                .thenAnswer(invocation -> {
                    HttpRequest request = invocation.getArgument(0);
                    if (request.uri().getPath().equals("/utils/token_counter")) {
                        @SuppressWarnings("unchecked")
                        HttpResponse<String> count = mock(HttpResponse.class);
                        when(count.statusCode()).thenReturn(200);
                        when(count.body()).thenReturn("{\"total_tokens\":20}");
                        return count;
                    }
                    var bytes = new ByteArrayOutputStream();
                    request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<ByteBuffer>() {
                        public void onSubscribe(Flow.Subscription subscription) { subscription.request(Long.MAX_VALUE); }
                        public void onNext(ByteBuffer buffer) {
                            byte[] part = new byte[buffer.remaining()];
                            buffer.get(part);
                            bytes.writeBytes(part);
                        }
                        public void onError(Throwable error) { throw new AssertionError(error); }
                        public void onComplete() {}
                    });
                    requests.add(bytes.toString(StandardCharsets.UTF_8));
                    if (block) throw new HttpTimeoutException("Test timeout");
                    String body = replies.poll();
                    @SuppressWarnings("unchecked")
                    HttpResponse<String> response = mock(HttpResponse.class);
                    when(response.statusCode()).thenReturn(status);
                    when(response.body()).thenReturn(body == null ? ANSWER : body);
                    return response;
                });
    }

    @AfterEach void stop() { sdk.close(); }

    private SessionService service(AgentTelemetry tracing) throws Exception {
        var skills = new SkillRegistry();
        var tools = new ToolRegistry(List.of(new LoadSkillTool(skills)), json, tracing);
        var gateway = new LlmGatewayClient(json, "http://gateway.test",
                "secret-api-key", 1, tracing, http);
        return new SessionService(new AgentRunner(gateway, tools, skills, "burmalda", 2, 4, 16384, 1500, 900), tracing);
    }

    private static String attr(SpanData span, String name) {
        return span.getAttributes().get(AttributeKey.stringKey(name));
    }
    private SpanData named(String name) {
        return exporter.getFinishedSpanItems().stream().filter(s -> s.getName().equals(name)).findFirst().orElseThrow();
    }

    @Test void capturesFullTurnWithSkillToolErrorAndReasoning() throws Exception {
        replies.add("""
                {"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":null,
                "tool_calls":[{"id":"c1","type":"function","function":{"name":"load_skill","arguments":"{\\"id\\":\\"study-quiz\\"}"}},
                {"id":"c2","type":"function","function":{"name":"missing","arguments":"{}"}}]}}]}
                """);
        var service = service(telemetry);
        String session = service.createSession().id();
        assertEquals("Done", service.sendMessage(session, "Quiz me").content());
        var spans = exporter.getFinishedSpanItems();
        assertEquals(5, spans.size());
        var turn = named("agent.turn");
        assertEquals(session, attr(turn, "session.id"));
        assertEquals("Quiz me", attr(turn, "input.value"));
        assertEquals("Done", attr(turn, "output.value"));
        for (var span : spans) {
            assertEquals(turn.getTraceId(), span.getTraceId());
            if (span != turn) assertEquals(turn.getSpanId(), span.getParentSpanId());
            assertTrue(span.getEndEpochNanos() >= span.getStartEpochNanos());
            assertFalse(span.getAttributes().toString().contains("secret-api-key"));
        }
        assertEquals("c1", attr(named("tool.load_skill"), "tool_call.id"));
        assertTrue(attr(named("tool.load_skill"), "output.value").contains("задавай по одному"));
        assertEquals(StatusCode.ERROR, named("tool.missing").getStatus().getStatusCode());
        var llm = spans.stream().filter(s -> s.getName().equals("llm.chat")).toList();
        assertEquals(requests.get(0), attr(llm.get(0), "input.value"));
        assertEquals(requests.get(1), attr(llm.get(1), "input.value"));
        assertEquals(ANSWER, attr(llm.get(1), "output.value"));
        assertEquals("Some reasoning", attr(llm.get(1), "llm.reasoning_content"));
        assertTrue(attr(llm.get(0), "llm.input_messages.0.message.content").contains("study-quiz"));
        assertNotNull(attr(llm.get(0), "llm.tools.0.tool.json_schema"));
        assertEquals(2, service.getMessages(session).size());
        assertFalse(service.getMessages(session).toString().contains("Some reasoning"));
        service.sendMessage(session, "Next");
        assertFalse(requests.get(2).contains("Some reasoning"));
        assertFalse(Span.current().getSpanContext().isValid());
    }

    @Test void errorsKeepRawResponseAndMarkBothSpans() throws Exception {
        for (String invalid : List.of("not json", "{}")) {
            exporter.reset();
            replies.add(invalid);
            var service = service(telemetry);
            String id = service.createSession().id();
            assertThrows(ResponseStatusException.class, () -> service.sendMessage(id, "Hello"));
            assertEquals(invalid, attr(named("llm.chat"), "output.value"));
            assertTrue(exporter.getFinishedSpanItems().stream()
                    .allMatch(s -> s.getStatus().getStatusCode() == StatusCode.ERROR));
            assertTrue(service.getMessages(id).isEmpty());
        }
        exporter.reset();
        status = 503;
        var service = service(telemetry);
        assertThrows(ResponseStatusException.class, () -> service.sendMessage(service.createSession().id(), "Hi"));
        assertEquals(503L, named("llm.chat").getAttributes().get(AttributeKey.longKey("http.response.status_code")));
    }

    @Test void timeoutClosesTraceAndSessionCanRecover() throws Exception {
        block = true;
        var service = service(telemetry);
        String id = service.createSession().id();
        var error = assertThrows(ResponseStatusException.class, () -> service.sendMessage(id, "Hi"));
        assertEquals(504, error.getStatusCode().value());
        assertEquals(StatusCode.ERROR, named("agent.turn").getStatus().getStatusCode());
        assertEquals(StatusCode.ERROR, named("llm.chat").getStatus().getStatusCode());
        block = false;
        assertEquals("Done", service.sendMessage(id, "Retry").content());
        assertFalse(Span.current().getSpanContext().isValid());
    }

    @Test void concurrentSessionsHaveIndependentTraces() throws Exception {
        var service = service(telemetry);
        var pool = Executors.newFixedThreadPool(2);
        try {
            String a = service.createSession().id(), b = service.createSession().id();
            var first = pool.submit(() -> service.sendMessage(a, "A"));
            var second = pool.submit(() -> service.sendMessage(b, "B"));
            first.get(5, TimeUnit.SECONDS);
            second.get(5, TimeUnit.SECONDS);
            var groups = exporter.getFinishedSpanItems().stream().collect(java.util.stream.Collectors.groupingBy(SpanData::getTraceId));
            assertEquals(2, groups.size());
            for (var spans : groups.values()) {
                assertEquals(2, spans.size());
                var turn = spans.stream().filter(s -> s.getName().equals("agent.turn")).findFirst().orElseThrow();
                var llm = spans.stream().filter(s -> s.getName().equals("llm.chat")).findFirst().orElseThrow();
                assertEquals(turn.getSpanId(), llm.getParentSpanId());
                assertEquals(attr(turn, "input.value"), attr(llm, "llm.input_messages.1.message.content"));
            }
        } finally { pool.shutdownNow(); }
    }

    @Test void unavailableCollectorDoesNotBreakAgent() throws Exception {
        var attempted = new CountDownLatch(1);
        SpanExporter failing = new SpanExporter() {
            public CompletableResultCode export(Collection<SpanData> spans) {
                attempted.countDown();
                return CompletableResultCode.ofFailure();
            }
            public CompletableResultCode flush() { return CompletableResultCode.ofSuccess(); }
            public CompletableResultCode shutdown() { return CompletableResultCode.ofSuccess(); }
        };
        try (var exporting = OpenTelemetrySdk.builder().setTracerProvider(SdkTracerProvider.builder()
                .addSpanProcessor(BatchSpanProcessor.builder(failing).build()).build()).build()) {
            var service = service(new AgentTelemetry(exporting, json, 262144));
            assertEquals("Done", service.sendMessage(service.createSession().id(), "Hello").content());
            exporting.getSdkTracerProvider().forceFlush().join(5, TimeUnit.SECONDS);
            assertTrue(attempted.await(1, TimeUnit.SECONDS));
            assertEquals("Done", service.sendMessage(service.createSession().id(), "Again").content());
        }
    }

    @Test void contentTruncationIsExplicitAndDisabledTelemetryRecordsNothing() throws Exception {
        var small = new AgentTelemetry(sdk, json, 4);
        small.observe("limited", "TOOL", span -> { span.output("123😀567", false); return null; });
        var span = named("limited");
        assertEquals("123", attr(span, "output.value"));
        assertEquals(true, span.getAttributes().get(AttributeKey.booleanKey("output.value.truncated")));
        try (var disabled = new TelemetryConfiguration().openTelemetry(false, "not-used", "test")) {
            var service = service(new AgentTelemetry(disabled, json, 262144));
            assertEquals("Done", service.sendMessage(service.createSession().id(), "Hi").content());
            assertEquals(1, exporter.getFinishedSpanItems().size());
        }
    }
}
