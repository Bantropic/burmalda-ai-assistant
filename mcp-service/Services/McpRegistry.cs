using System.Text.Json;
using mcp_service.Models;

namespace mcp_service.Services;

public class McpRegistry(IEnumerable<IMcpClient> clients)
{
    private Dictionary<string, IMcpClient>? _toolMap;
    private readonly SemaphoreSlim _lock = new(1, 1);
    
    private async Task<Dictionary<string, IMcpClient>> GetToolMapAsync(CancellationToken ct)
    {
        if (_toolMap != null) return _toolMap;

        await _lock.WaitAsync(ct);
        try
        {
            if (_toolMap != null) return _toolMap;

            var map = new Dictionary<string, IMcpClient>();
            foreach (var client in clients)
            {
                try
                {
                    var tools = await client.GetToolsAsync(ct);
                    foreach (var tool in tools)
                    {
                        map[tool.Function.Name] = client;
                    }
                }
                catch (Exception)
                {
                    // ignored
                }
            }
            _toolMap = map;
            return map;
        }
        finally
        {
            _lock.Release();
        }
    }

    public async Task<IEnumerable<ToolDefinition>> GetAllToolsAsync(CancellationToken ct = default)
    {
        var allTools = new List<ToolDefinition>();
        foreach (var client in clients)
        {
            try
            {
                allTools.AddRange(await client.GetToolsAsync(ct));
            }
            catch
            {
                // ignored
            }
        }
        return allTools;
    }

    public async Task<string> CallToolAsync(string name, string arguments, CancellationToken ct = default)
    {
        var map = await GetToolMapAsync(ct);

        if (map.TryGetValue(name, out var client))
            return await client.CallToolAsync(name, arguments, ct);
        
        return JsonSerializer.Serialize(new { error = $"Tool '{name}' not found on any MCP server" });
    }
}