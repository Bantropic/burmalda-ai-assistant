package burmalda.tools;

import com.fasterxml.jackson.databind.*;
import burmalda.observability.AgentTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import java.util.*;

@Component
public class ToolRegistry {
    private final Map<String, AgentTool<?>> tools = new TreeMap<>();
    private final List<ToolDefinition> definitions;
    private final ObjectMapper json;
    private final AgentTelemetry telemetry;
    private final McpServiceClient mcp;

    public ToolRegistry(List<AgentTool<?>> discovered, ObjectMapper json, AgentTelemetry telemetry) {
        this(discovered, json, telemetry, McpServiceClient.disabled());
    }

    @Autowired
    public ToolRegistry(List<AgentTool<?>> discovered, ObjectMapper json, AgentTelemetry telemetry,
                        McpServiceClient mcp) {
        this.json = json;
        this.telemetry = telemetry;
        this.mcp = mcp;
        var definitions = new ArrayList<ToolDefinition>();
        for (var tool : discovered) {
            if (!tool.name().matches("[a-zA-Z0-9_-]{1,64}") || tool.description().isBlank())
                throw new IllegalArgumentException("Invalid tool metadata: " + tool.name());
            if (tools.putIfAbsent(tool.name(), tool) != null)
                throw new IllegalArgumentException("Duplicate tool: " + tool.name());
            if (!tool.parametersType().isRecord())
                throw new IllegalArgumentException("Tool parameters must be a record: " + tool.name());
            definitions.add(new ToolDefinition("function", new ToolDefinition.Function(
                    tool.name(), tool.description(), schema(tool.parametersType(), new HashSet<>()))));
        }
        definitions.sort(Comparator.comparing(d -> d.function().name()));
        this.definitions = List.copyOf(definitions);
    }

    public List<ToolDefinition> definitions() {
        var available = new LinkedHashMap<String, ToolDefinition>();
        definitions.forEach(tool -> available.put(tool.function().name(), tool));
        mcp.definitions().forEach(tool -> available.putIfAbsent(tool.function().name(), tool));
        return List.copyOf(available.values());
    }

    public String execute(String name, String arguments) {
        return execute(name, arguments, null);
    }

    public String execute(String name, String arguments, String callId) {
        return execute(name, arguments, callId, definitions);
    }

    public String execute(String name, String arguments, String callId, List<ToolDefinition> available) {
        return telemetry.observe("tool." + name, "TOOL", observation -> {
            observation.text("tool.name", name);
            observation.text("tool_call.id", callId);
            observation.text("tool.parameters", arguments);
            observation.input(arguments, true);
            String result = executeInternal(name, arguments, available);
            observation.output(result, false);
            return result;
        });
    }

    private String executeInternal(String name, String arguments, List<ToolDefinition> available) {
        var tool = tools.get(name);
        if (tool == null && available.stream().noneMatch(definition -> definition.function().name().equals(name)))
            return error("Unknown tool: " + name);
        try {
            var node = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(arguments);
            if (tool == null) {
                if (node == null || !node.isObject()) throw new IllegalArgumentException("Expected object");
                return mcp.call(name, node.toString());
            }
            validate(node, tool.parametersType());
            return invoke(tool, node);
        } catch (IllegalArgumentException | com.fasterxml.jackson.core.JsonProcessingException e) {
            return error("Invalid arguments or unavailable resource: " + e.getMessage());
        } catch (Exception e) {
            LoggerFactory.getLogger(ToolRegistry.class).warn("Tool {} failed", name, e);
            return error("Tool execution failed");
        }
    }

    private <P> String invoke(AgentTool<P> tool, JsonNode node) throws Exception {
        P params = json.treeToValue(node, tool.parametersType());
        return Objects.requireNonNull(tool.execute(params), "Tool returned null");
    }

    private String error(String message) {
        Span.current().setStatus(StatusCode.ERROR, message);
        return json.createObjectNode().put("error", message).toString();
    }

    private ObjectNode schema(Class<?> type, Set<Class<?>> parents) {
        var node = json.createObjectNode();
        if (type == String.class) return node.put("type", "string");
        if (type == boolean.class || type == Boolean.class) return node.put("type", "boolean");
        if (type == int.class || type == Integer.class || type == long.class || type == Long.class)
            return node.put("type", "integer");
        if (type == double.class || type == Double.class) return node.put("type", "number");
        if (type.isEnum()) {
            node.put("type", "string");
            var values = node.putArray("enum");
            for (var value : type.getEnumConstants()) values.add(((Enum<?>) value).name());
            return node;
        }
        if (!type.isRecord() || !parents.add(type))
            throw new IllegalArgumentException("Unsupported tool parameter type: " + type.getName());
        node.put("type", "object").put("additionalProperties", false);
        var properties = node.putObject("properties");
        var required = node.putArray("required");
        for (var field : type.getRecordComponents()) {
            var annotation = field.getAnnotation(ToolParam.class);
            if (annotation == null || annotation.description().isBlank())
                throw new IllegalArgumentException("Missing @ToolParam: " + field.getName());
            if (!annotation.required() && field.getType().isPrimitive())
                throw new IllegalArgumentException("Optional parameters must use boxed types: " + field.getName());
            var property = schema(field.getType(), parents).put("description", annotation.description());
            properties.set(field.getName(), property);
            if (annotation.required()) required.add(field.getName());
        }
        parents.remove(type);
        return node;
    }

    private void validate(JsonNode node, Class<?> type) {
        if (node == null || node.isNull()) throw new IllegalArgumentException("Null arguments are not allowed");
        if (type.isRecord()) {
            if (!node.isObject()) throw new IllegalArgumentException("Expected object");
            var known = new HashSet<String>();
            for (var field : type.getRecordComponents()) {
                known.add(field.getName());
                if (!node.has(field.getName())) {
                    if (field.getAnnotation(ToolParam.class).required())
                        throw new IllegalArgumentException("Missing parameter: " + field.getName());
                } else validate(node.get(field.getName()), field.getType());
            }
            node.fieldNames().forEachRemaining(name -> {
                if (!known.contains(name)) throw new IllegalArgumentException("Unknown parameter: " + name);
            });
        } else {
            boolean valid = type == String.class || type.isEnum() ? node.isTextual()
                    : type == boolean.class || type == Boolean.class ? node.isBoolean()
                    : type == int.class || type == Integer.class ? node.isIntegralNumber() && node.canConvertToInt()
                    : type == long.class || type == Long.class ? node.isIntegralNumber() && node.canConvertToLong()
                    : node.isNumber();
            if (!valid) throw new IllegalArgumentException("Wrong type for " + type.getSimpleName());
        }
    }
}
