using ModelContextProtocol.Client;
using mcp_service.Models;
using mcp_service.Services;
using McpClient = mcp_service.Services.McpClient;

var builder = WebApplication.CreateBuilder(args);

// GitHub (HTTP + Bearer Token)
var githubUrl = builder.Configuration["Mcp:GitHub:Url"]
                ?? "http://github-mcp:8082/mcp";
var githubToken = builder.Configuration["GitHub:Token"]
                  ?? builder.Configuration["GITHUB_TOKEN"]!;

var githubProvider = new GitHubTokenProvider(githubToken);
var githubTransport = new HttpClientTransport(
    new HttpClientTransportOptions
    {
        Endpoint = new Uri(githubUrl),
        TransportMode = HttpTransportMode.StreamableHttp,
    },
    httpClient: new HttpClient(new BearerTokenHandler(githubProvider)),
    ownsHttpClient: true);

builder.Services.AddSingleton<IMcpClient>(new McpClient(githubTransport));

// Ozon (Stdio через Docker CLI)
var ozonTransport = new StdioClientTransport(new StdioClientTransportOptions
{
    Name = "OzonMCP",
    Command = "docker",
    Arguments = ["run", "-i", "--rm", "--init", "--shm-size=1g", "ozon-customer-mcp:latest"]
});

builder.Services.AddSingleton<IMcpClient>(new McpClient(ozonTransport));

// Google (OAuth)
var googleClientId = builder.Configuration["Google:ClientId"]!;
var googleClientSecret = builder.Configuration["Google:ClientSecret"]!;
var googleRefreshToken = builder.Configuration["Google:RefreshToken"]!;

// Google Calendar
var calendarProvider = new GoogleOAuthTokenProvider(
    googleClientId, googleClientSecret, googleRefreshToken);

var calendarHttpClient = new HttpClient(
    new GoogleMcpHandler(new BearerTokenHandler(calendarProvider)));

var calendarTransport = new HttpClientTransport(
    new HttpClientTransportOptions
    {
        Endpoint = new Uri("https://calendarmcp.googleapis.com/mcp/v1"),
        TransportMode = HttpTransportMode.StreamableHttp,
    },
    httpClient: calendarHttpClient,
    ownsHttpClient: true);

builder.Services.AddSingleton<IMcpClient>(new McpClient(calendarTransport));

// Google Sheets
var sheetsProvider = new GoogleOAuthTokenProvider(
    googleClientId, googleClientSecret, googleRefreshToken);

var sheetsHttpClient = new HttpClient(
    new GoogleMcpHandler(new BearerTokenHandler(sheetsProvider)));

var sheetsTransport = new HttpClientTransport(
    new HttpClientTransportOptions
    {
        Endpoint = new Uri("https://sheetsmcp.googleapis.com/mcp/v1"),
        TransportMode = HttpTransportMode.StreamableHttp,
    },
    httpClient: sheetsHttpClient,
    ownsHttpClient: true);

builder.Services.AddSingleton<IMcpClient>(new McpClient(sheetsTransport));

builder.Services.AddSingleton<McpRegistry>();

var app = builder.Build();

app.MapGet("/health", async (McpRegistry registry, CancellationToken ct) =>
{
    try
    {
        var tools = await registry.GetAllToolsAsync(ct);
        return Results.Ok(new { status = "Healthy", toolCount = tools.Count() });
    }
    catch (Exception ex)
    {
        return Results.Problem($"MCP unreachable: {ex.Message}", statusCode: 503);
    }
});

app.MapGet("/health/diag", async (IEnumerable<IMcpClient> clients, CancellationToken ct) =>
{
    var results = new List<object>();
    
    foreach (var client in clients)
    {
        var clientType = client.GetType().Name;
        try
        {
            var tools = await client.GetToolsAsync(ct);
            results.Add(new { 
                Client = clientType, 
                Status = "OK", 
                ToolCount = tools.Count() 
            });
        }
        catch (Exception ex)
        {
            results.Add(new { 
                Client = clientType, 
                Status = "FAILED", 
                Error = ex.Message 
            });
        }
    }
    
    return Results.Ok(results);
});

app.MapGet("/tools", async (McpRegistry registry) =>
{
    var tools = await registry.GetAllToolsAsync();
    return Results.Ok(tools);
});

app.MapPost("/tools/call", async (ToolCallRequest request, McpRegistry registry) =>
{
    var result = await registry.CallToolAsync(request.Name, request.Arguments);
    return Results.Ok(new ToolCallResponse(result));
});

app.Run();