namespace mcp_service.Services;

public interface ITokenProvider
{
    Task<string> GetAccessTokenAsync(CancellationToken ct = default);
}