package burmalda.observability;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.util.function.Function;

@Component
public class AgentTelemetry {
    private final Tracer tracer;
    private final int maxChars;
    private final ObjectMapper json;

    public AgentTelemetry(OpenTelemetry telemetry, ObjectMapper json,
            @Value("${observability.max-content-chars:262144}") int maxChars) {
        if (maxChars < 1) throw new IllegalArgumentException("Telemetry content limit must be positive");
        this.tracer = telemetry.getTracer("burmalda.agent");
        this.json = json;
        this.maxChars = maxChars;
    }

    public <T> T observe(String name, String kind, Function<Observation, T> action) {
        var span = tracer.spanBuilder(name).setAttribute("openinference.span.kind", kind).startSpan();
        try (var scope = span.makeCurrent()) {
            try {
                return action.apply(new Observation(span));
            } catch (RuntimeException e) {
                span.setStatus(StatusCode.ERROR, e.getClass().getSimpleName());
                span.recordException(e);
                throw e;
            }
        } finally {
            span.end();
        }
    }

    public final class Observation {
        private final Span span;
        private Observation(Span span) { this.span = span; }

        public void text(String key, String value) {
            if (!span.isRecording() || value == null) return;
            if (value.length() > maxChars) {
                span.setAttribute(key + ".truncated", true);
                span.setAttribute(key + ".original_length", value.length());
                int end = maxChars;
                if (Character.isHighSurrogate(value.charAt(end - 1))) end--;
                value = value.substring(0, end);
            }
            span.setAttribute(key, value);
        }
        public void number(String key, long value) { span.setAttribute(key, value); }
        public void input(String value, boolean isJson) {
            text("input.mime_type", isJson ? "application/json" : "text/plain");
            text("input.value", value);
        }
        public void output(String value, boolean isJson) {
            text("output.mime_type", isJson ? "application/json" : "text/plain");
            text("output.value", value);
        }

        // Read a separate tree so provider-specific fields survive DTO deserialization.
        public void response(String body) {
            output(body, true);
            if (!span.isRecording()) return;
            try {
                var root = json.readTree(body);
                if (root == null) return;
                var choice = root.path("choices").path(0);
                text("llm.finish_reason", choice.path("finish_reason").textValue());
                text("llm.response.model", root.path("model").textValue());
                message("llm.output_messages.0", choice.path("message"));
                text("llm.reasoning_content", choice.path("message").path("reasoning_content").textValue());
            } catch (Exception ignored) {
                // The gateway validates the response; telemetry must not change its behavior.
            }
        }
        public void request(String body) {
            input(body, true);
            if (!span.isRecording()) return;
            try {
                var root = json.readTree(body);
                text("llm.model_name", root.path("model").textValue());
                int i = 0;
                for (var message : root.path("messages")) message("llm.input_messages." + i++, message);
                i = 0;
                for (var tool : root.path("tools")) text("llm.tools." + i++ + ".tool.json_schema", tool.toString());
            } catch (Exception ignored) {
                // Request serialization is owned by the gateway client.
            }
        }
        private void message(String prefix, JsonNode message) {
            text(prefix + ".message.role", message.path("role").textValue());
            text(prefix + ".message.content", message.path("content").textValue());
            text(prefix + ".message.tool_call_id", message.path("tool_call_id").textValue());
            int i = 0;
            for (var call : message.path("tool_calls")) {
                String key = prefix + ".message.tool_calls." + i++;
                text(key + ".tool_call.id", call.path("id").textValue());
                text(key + ".tool_call.function.name", call.path("function").path("name").textValue());
                text(key + ".tool_call.function.arguments", call.path("function").path("arguments").textValue());
            }
        }
    }
}
