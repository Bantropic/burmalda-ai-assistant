using System.Text.Json;
using mcp_service.Models;
using ModelContextProtocol.Client;
using ModelContextProtocol.Protocol;

namespace mcp_service.Services;

public class McpClient : IMcpClient, IAsyncDisposable
{
    private readonly Lazy<Task<ModelContextProtocol.Client.McpClient>> _client;
    private static readonly JsonElement EmptySchema = JsonDocument.Parse("{}").RootElement.Clone();
    
    public McpClient(string endpointUrl)
    {
        _client = new Lazy<Task<ModelContextProtocol.Client.McpClient>>(async () =>
        {
            var transport = new HttpClientTransport(new()
            {
                Endpoint = new Uri(endpointUrl),
                TransportMode = HttpTransportMode.StreamableHttp,
            });
            return await ModelContextProtocol.Client.McpClient.CreateAsync(transport);
        });
    }
    
    public McpClient(IClientTransport transport)
    {
        _client = new Lazy<Task<ModelContextProtocol.Client.McpClient>>(async () =>
            await ModelContextProtocol.Client.McpClient.CreateAsync(transport));
    }

    public async Task<IEnumerable<ToolDefinition>> GetToolsAsync(CancellationToken ct = default)
    {
        var client = await _client.Value;
        var mcpTools = await client.ListToolsAsync(cancellationToken: ct);

        var result = new List<ToolDefinition>();
        foreach (var tool in mcpTools)
        {
            var parameters = tool.JsonSchema.ValueKind
                is JsonValueKind.Undefined or JsonValueKind.Null
                ? EmptySchema
                : tool.JsonSchema.Clone();

            result.Add(new ToolDefinition(
                Type: "function",
                Function: new FunctionDefinition(
                    Name: tool.Name,
                    Description: tool.Description ?? "",
                    Parameters: parameters
                )
            ));
        }
        return result;
    }

    public async Task<string> CallToolAsync(string name, string arguments, CancellationToken ct = default)
    {
        try
        {
            var client = await _client.Value;
            // Аргументы в SDK передаются как Dictionary<string, object?>
            // Нам нужно распарсить строку arguments, которую передает Java-ядро
            var argsDict = JsonSerializer.Deserialize<Dictionary<string, object?>>(arguments) 
                           ?? new Dictionary<string, object?>();

            var result = await client.CallToolAsync(name, argsDict, cancellationToken: ct);

            // Результат (CallToolResult) содержит список ContentBlock
            // Нам нужно вернуть строку, как в Java. Склеим все текстовые блоки
            var textResult = string.Join("\n", result.Content
                .OfType<TextContentBlock>()
                .Select(block => block.Text));

            return textResult;
        }
        catch (Exception ex)
        {
            return JsonSerializer.Serialize(new { error = $"Tool execution failed: {ex.Message}" });
        }
    }

    public async ValueTask DisposeAsync()
    {
        var client = await _client.Value;
        await client.DisposeAsync();
    }
}