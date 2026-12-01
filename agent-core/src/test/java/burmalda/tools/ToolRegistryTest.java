package burmalda.tools;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ToolRegistryTest {
    private static burmalda.observability.AgentTelemetry telemetry() {
        return new burmalda.observability.AgentTelemetry(io.opentelemetry.api.OpenTelemetry.noop(),
                new ObjectMapper(), 262144);
    }

    record Params(@ToolParam(description = "Count") int count,
                  @ToolParam(description = "Label", required = false) String label) {}
    static class Example implements AgentTool<Params> {
        public String name() { return "example"; }
        public String description() { return "Example tool"; }
        public Class<Params> parametersType() { return Params.class; }
        public String execute(Params p) { return "count=" + p.count(); }
    }
    @Test void buildsSchemaAndDispatchesTypedArguments() {
        var registry = new ToolRegistry(List.of(new Example()), new ObjectMapper(), telemetry());
        var schema = registry.definitions().get(0).function().parameters();
        assertEquals("integer", schema.at("/properties/count/type").asText());
        assertEquals("count", schema.at("/required/0").asText());
        assertEquals(1, schema.get("required").size());
        assertEquals("count=3", registry.execute("example", "{\"count\":3}"));
        for (String invalid : List.of("{}", "null", "[]", "{\"count\":\"3\"}",
                "{\"count\":3,\"extra\":true}", "{\"count\":null}", "{\"count\":3} {}")) {
            assertTrue(registry.execute("example", invalid).contains("error"), invalid);
        }
        assertTrue(registry.execute("missing", "{}").contains("Unknown tool"));
        assertThrows(IllegalArgumentException.class,
                () -> new ToolRegistry(List.of(new Example(), new Example()), new ObjectMapper(), telemetry()));
    }
}
