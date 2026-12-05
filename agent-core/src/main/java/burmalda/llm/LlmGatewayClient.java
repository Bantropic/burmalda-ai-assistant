package burmalda.llm;

import burmalda.observability.AgentTelemetry;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import static org.springframework.http.HttpStatus.*;

@Component
public class LlmGatewayClient {
    private final AgentTelemetry telemetry;
    private final ObjectMapper json;
    private final HttpClient http;
    private final URI endpoint;
    private final URI tokenCounterEndpoint;
    private final String apiKey;
    private final Duration timeout;
    private final String upstreamModel;

    @Autowired
    public LlmGatewayClient(ObjectMapper json,
            @Value("${llm.base-url}") String baseUrl,
            @Value("${llm.api-key}") String apiKey,
            @Value("${llm.timeout-seconds}") long timeoutSeconds,
            @Value("${LITELLM_MODEL:}") String upstreamModel, AgentTelemetry telemetry) {
        this(json, baseUrl, apiKey, timeoutSeconds, upstreamModel, telemetry,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
    }

    LlmGatewayClient(ObjectMapper json, String baseUrl, String apiKey, long timeoutSeconds, String upstreamModel,
            AgentTelemetry telemetry, HttpClient http) {
        if (timeoutSeconds <= 0) throw new IllegalArgumentException("LLM timeout must be positive");
        this.telemetry = telemetry;
        this.json = json;
        this.endpoint = URI.create(baseUrl.replaceAll("/+$", "") + "/chat/completions");
        this.tokenCounterEndpoint = URI.create(baseUrl.replaceAll("/+$", "").replaceFirst("/v1$", "")
                + "/utils/token_counter");
        this.apiKey = apiKey;
        this.timeout = Duration.ofSeconds(timeoutSeconds);
        this.upstreamModel = upstreamModel;
        this.http = http;
    }

    public LlmResponse complete(LlmRequest request) {
        return telemetry.observe("llm.chat", "LLM", observation -> complete(request, observation));
    }

    private LlmResponse complete(LlmRequest request, AgentTelemetry.Observation observation) {
        try {
            String body = json.writeValueAsString(request);
            observation.input(body, true);
            observation.text("llm.model_name", request.model());
            try {
                var response = post(endpoint, body);
                observation.number("http.response.status_code", response.statusCode());
                var cost = response.headers().firstValue("x-litellm-response-cost");
                observation.cost(cost.orElse(null), upstreamModel);
                observation.response(response.body(), request.model(), upstreamModel);
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    throw new ResponseStatusException(BAD_GATEWAY,
                            "LLM gateway returned HTTP " + response.statusCode());
                }
                var result = json.readValue(response.body(), LlmResponse.class);
                if (result == null || result.choices() == null || result.choices().isEmpty()
                        || result.choices().get(0) == null || result.choices().get(0).message() == null
                        || !"assistant".equals(result.choices().get(0).message().role())
                        || !validChoice(result.choices().get(0))) {
                    throw new ResponseStatusException(BAD_GATEWAY, "LLM gateway returned an incomplete or invalid answer");
                }
                return result;
            } finally {
                // Message and tool attributes can fill the span limit in long conversations.
                observation.requestDetails(body);
            }
        } catch (JsonProcessingException exception) {
            throw new ResponseStatusException(BAD_GATEWAY, "Invalid LLM gateway JSON");
        }
    }

    public long countTokens(LlmRequest request) {
        try {
            var input = json.valueToTree(request);
            var payload = json.createObjectNode();
            payload.set("model", input.get("model"));
            payload.set("messages", input.get("messages"));
            if (input.has("tools")) payload.set("tools", input.get("tools"));
            var response = post(tokenCounterEndpoint, json.writeValueAsString(payload));
            if (response.statusCode() / 100 != 2)
                throw new ResponseStatusException(BAD_GATEWAY, "Token counter returned HTTP " + response.statusCode());
            var root = json.readTree(response.body());
            var count = root == null ? null : root.get("total_tokens");
            if (count == null || !count.isIntegralNumber() || !count.canConvertToLong() || count.longValue() < 0)
                throw new ResponseStatusException(BAD_GATEWAY, "Invalid token counter response");
            return count.longValue();
        } catch (JsonProcessingException exception) {
            throw new ResponseStatusException(BAD_GATEWAY, "Invalid token counter JSON");
        }
    }

    private HttpResponse<String> post(URI uri, String body) {
        if (apiKey.isBlank())
            throw new ResponseStatusException(SERVICE_UNAVAILABLE, "LLM gateway key is not configured");
        try {
            var httpRequest = HttpRequest.newBuilder(uri)
                    .timeout(timeout)
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            return http.send(httpRequest, HttpResponse.BodyHandlers.ofString());
        } catch (HttpTimeoutException exception) {
            throw new ResponseStatusException(GATEWAY_TIMEOUT, "LLM gateway timed out");
        } catch (IOException exception) {
            throw new ResponseStatusException(BAD_GATEWAY, "LLM gateway is unavailable");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(SERVICE_UNAVAILABLE, "LLM request interrupted");
        }
    }
    static boolean validChoice(LlmResponse.Choice choice) {
        var message = choice.message();
        if (!message.hasToolCalls()) return "stop".equals(choice.finishReason())
                && message.content() != null && !message.content().isBlank();
        if (!"tool_calls".equals(choice.finishReason()) && !"stop".equals(choice.finishReason())) return false;
        var ids = new java.util.HashSet<String>();
        for (var call : message.toolCalls()) {
            if (call == null || call.id() == null || call.id().isBlank() || !ids.add(call.id())
                    || !"function".equals(call.type()) || call.function() == null
                    || call.function().name() == null || call.function().name().isBlank()
                    || call.function().arguments() == null) return false;
        }
        return true;
    }

}
