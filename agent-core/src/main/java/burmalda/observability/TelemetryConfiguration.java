package burmalda.observability;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.SpanLimits;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import java.time.Duration;

@Configuration
public class TelemetryConfiguration {
    @Bean(destroyMethod = "close")
    public OpenTelemetrySdk openTelemetry(
            @Value("${observability.enabled:false}") boolean enabled,
            @Value("${observability.endpoint}") String endpoint,
            @Value("${observability.project}") String project) {
        var provider = SdkTracerProvider.builder()
                .setResource(Resource.create(Attributes.of(
                        AttributeKey.stringKey("service.name"), "burmalda-agent-core",
                        AttributeKey.stringKey("openinference.project.name"), project)))
                .setSpanLimits(SpanLimits.builder().setMaxNumberOfAttributes(2048).build())
                .setSampler(enabled ? Sampler.alwaysOn() : Sampler.alwaysOff());
        if (enabled) {
            var exporter = OtlpHttpSpanExporter.builder().setEndpoint(endpoint)
                    .setTimeout(Duration.ofSeconds(2)).build();
            provider.addSpanProcessor(BatchSpanProcessor.builder(exporter)
                    .setMaxQueueSize(256).setMaxExportBatchSize(16)
                    .setScheduleDelay(Duration.ofSeconds(1))
                    .setExporterTimeout(Duration.ofSeconds(3)).build());
        }
        return OpenTelemetrySdk.builder().setTracerProvider(provider.build()).build();
    }
}
