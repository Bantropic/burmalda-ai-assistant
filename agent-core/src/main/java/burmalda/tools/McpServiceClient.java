package burmalda.tools;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
public class McpServiceClient {
    private static final Logger LOG = LoggerFactory.getLogger(McpServiceClient.class);
    private final RestClient discovery;
    private final RestClient execution;

    @Autowired
    public McpServiceClient(@Value("${mcp.service-url}") String baseUrl,
                            @Value("${mcp.timeout-seconds}") int timeoutSeconds) {
        this(baseUrl.isBlank() ? null : client(baseUrl, Duration.ofSeconds(7)),
                baseUrl.isBlank() ? null : client(baseUrl, Duration.ofSeconds(timeoutSeconds + 2L)));
    }

    McpServiceClient(RestClient discovery, RestClient execution) {
        this.discovery = discovery;
        this.execution = execution;
    }

    static McpServiceClient disabled() {
        return new McpServiceClient(null, null);
    }

    public List<ToolDefinition> definitions() {
        if (discovery == null) return List.of();
        try {
            var tools = discovery.get().uri("/tools").retrieve().body(ToolDefinition[].class);
            return tools == null ? List.of() : Arrays.stream(tools).filter(McpServiceClient::isFunction).toList();
        } catch (RestClientException e) {
            LOG.warn("MCP tools unavailable: {}", e.getClass().getSimpleName());
            return List.of();
        }
    }

    public String call(String name, String arguments) {
        var response = execution.post().uri("/tools/call").contentType(MediaType.APPLICATION_JSON)
                .body(new CallRequest(name, arguments)).retrieve().body(CallResponse.class);
        if (response == null || response.result() == null)
            throw new IllegalStateException("MCP service returned no result");
        return response.result();
    }

    private static boolean isFunction(ToolDefinition tool) {
        if (tool == null || !"function".equals(tool.type()) || tool.function() == null) return false;
        var function = tool.function();
        return function.name() != null && function.name().matches("[a-zA-Z0-9_-]{1,64}")
                && function.parameters() != null && function.parameters().isObject();
    }

    private static RestClient client(String baseUrl, Duration timeout) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(timeout);
        return RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    private record CallRequest(String name, String arguments) {}
    private record CallResponse(String result) {}
}
