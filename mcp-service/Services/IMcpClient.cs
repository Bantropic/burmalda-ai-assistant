using mcp_service.Models;

namespace mcp_service.Services;

public interface IMcpClient
{
    /// <summary>
    /// Получить список инструментов от конкретного MCP-сервера
    /// </summary>
    Task<IEnumerable<ToolDefinition>> GetToolsAsync(CancellationToken ct = default);
    
    /// <summary>
    /// Выполнить инструмент
    /// </summary>
    Task<string> CallToolAsync(string name, string arguments, CancellationToken ct = default);
}