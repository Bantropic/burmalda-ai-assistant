package burmalda.tools;

import com.fasterxml.jackson.databind.JsonNode;

public record ToolDefinition(String type, Function function) {
    public record Function(String name, String description, JsonNode parameters) {}
}
