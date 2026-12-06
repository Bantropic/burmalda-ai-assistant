namespace mcp_service.Models;

using System.Text.Json;
using System.Text.Json.Serialization;

public record ToolDefinition(
    [property: JsonPropertyName("type")] string Type,
    [property: JsonPropertyName("function")] FunctionDefinition Function
);

public record FunctionDefinition(
    [property: JsonPropertyName("name")] string Name,
    [property: JsonPropertyName("description")] string Description,
    [property: JsonPropertyName("parameters")] JsonElement Parameters
);

public record ToolCallRequest(
    [property: JsonPropertyName("name")] string Name,
    [property: JsonPropertyName("arguments")] string Arguments
);

public record ToolCallResponse(
    [property: JsonPropertyName("result")] string Result
);