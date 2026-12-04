using System.Net;

namespace mcp_service.Services;

public class GoogleMcpHandler : DelegatingHandler
{
    public GoogleMcpHandler(HttpMessageHandler innerHandler) : base(innerHandler) { }

    // Если Google вернул 403, но в теле есть успешный JSON-RPC результат, то меняем статус на 200 OK, чтобы SDK смог прочитать тело
    protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
    {
        var response = await base.SendAsync(request, cancellationToken);
        
        if (response.StatusCode == HttpStatusCode.Forbidden)
        {
            var content = await response.Content.ReadAsStringAsync(cancellationToken);
            if (content.Contains("\"result\":") && !content.Contains("\"error\":"))
            {
                response.StatusCode = HttpStatusCode.OK;
                response.Content = new StringContent(content, System.Text.Encoding.UTF8, "application/json");
            }
        }

        return response;
    }
}