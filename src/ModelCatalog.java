import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

final class ModelCatalog {
    private static final URI SOURCE = URI.create("https://models.dev/api.json");
    private static final int MAX_BYTES = 20 * 1024 * 1024;
    private static volatile Map<String, Object> catalog = Map.of();
    private static long nextRefresh;

    static synchronized void refresh() {
        long now = System.currentTimeMillis();
        if (now < nextRefresh) return;
        nextRefresh = now + Duration.ofMinutes(10).toMillis();
        CompletableFuture.runAsync(ModelCatalog::download);
    }

    private static void download() {
        try {
            var request = HttpRequest.newBuilder(SOURCE).timeout(Duration.ofSeconds(10)).GET().build();
            var response = Gateway.client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (var body = response.body()) {
                if (response.statusCode() != 200) return;
                byte[] bytes = body.readNBytes(MAX_BYTES + 1);
                if (bytes.length > MAX_BYTES) return;
                var parsed = Json.obj(Json.parse(new String(bytes, StandardCharsets.UTF_8)));
                if (parsed.isEmpty()) return;
                catalog = parsed;
                synchronized (ModelCatalog.class) {
                    nextRefresh = System.currentTimeMillis() + Duration.ofHours(6).toMillis();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (java.io.IOException | IllegalArgumentException e) {
            // Keep the previous catalog. Live inference can work without catalog data.
        }
    }

    static Map<String, Object> details(Gateway.Route route, Map<String, Object> usage) {
        if (Gateway.mock) return Map.of();
        refresh();
        String provider = route.provider().equals("gemini") ? "google" : route.provider();
        var models = object(object(catalog.get(provider)).get("models"));
        return describe(object(models.get(route.model())), usage);
    }

    static Map<String, Object> describe(Map<String, Object> model, Map<String, Object> usage) {
        if (model.isEmpty()) return Map.of();
        var details = new LinkedHashMap<String, Object>();
        details.put("source", "https://models.dev");
        var limits = object(model.get("limit"));
        var prices = object(model.get("cost"));
        copy(limits, "context", details, "context_tokens");
        copy(limits, "output", details, "output_tokens");
        copy(prices, "input", details, "input_usd_per_million");
        copy(prices, "output", details, "output_usd_per_million");
        copy(prices, "cache_read", details, "cache_read_usd_per_million");
        copy(prices, "cache_write", details, "cache_write_usd_per_million");
        copy(model, "name", details, "name");
        copy(model, "reasoning", details, "reasoning");
        BigDecimal estimate = estimate(prices, usage);
        if (estimate != null) details.put("estimated_cost_usd", estimate);
        return details;
    }

    private static BigDecimal estimate(Map<String, Object> prices, Map<String, Object> usage) {
        if (!(prices.get("input") instanceof Number inputRate)
                || !(prices.get("output") instanceof Number outputRate)
                || !(usage.get("prompt_tokens") instanceof Number prompt)
                || !(usage.get("completion_tokens") instanceof Number completion)) return null;
        long cached = count(usage, "cached_input_tokens");
        long written = count(usage, "cache_write_tokens");
        long uncached = prompt.longValue() - cached - written;
        if (uncached < 0 || completion.longValue() < 0 || cached < 0 || written < 0) return null;
        BigDecimal readCost = cacheCost(prices, "cache_read", cached);
        BigDecimal writeCost = cacheCost(prices, "cache_write", written);
        if (readCost == null || writeCost == null) return null;
        return multiply(inputRate, uncached).add(multiply(outputRate, completion.longValue()))
                .add(readCost).add(writeCost).movePointLeft(6);
    }

    private static BigDecimal cacheCost(Map<String, Object> prices, String field, long tokens) {
        if (tokens == 0) return BigDecimal.ZERO;
        return prices.get(field) instanceof Number rate ? multiply(rate, tokens) : null;
    }

    private static BigDecimal multiply(Number rate, long tokens) {
        return new BigDecimal(rate.toString()).multiply(BigDecimal.valueOf(tokens));
    }

    private static long count(Map<String, Object> usage, String field) {
        return usage.get(field) instanceof Number n ? n.longValue() : 0;
    }

    private static Map<String, Object> object(Object value) {
        return value instanceof Map<?, ?> ? Json.obj(value) : Map.of();
    }

    private static void copy(Map<String, Object> source, String key, Map<String, Object> target, String name) {
        Object value = source.get(key);
        if (value != null) target.put(name, value);
    }
}
