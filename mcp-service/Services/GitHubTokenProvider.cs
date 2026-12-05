namespace mcp_service.Services;

public class GitHubTokenProvider : ITokenProvider
{
    private readonly string _token;

    public GitHubTokenProvider(string token)
    {
        _token = token;
    }

    public Task<string> GetAccessTokenAsync(CancellationToken ct = default)
    {
        return Task.FromResult(_token);
    }
}