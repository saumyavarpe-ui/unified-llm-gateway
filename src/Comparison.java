import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

final class Comparison {
    private static final Set<String> FIELDS = Set.of("provider", "model", "prompt", "api_key");
    private static final Map<String, String> ENDPOINTS = Map.of(
            "openai", Gateway.OPENAI_URL,
            "anthropic", Gateway.ANTHROPIC_URL,
            "gemini", Gateway.GEMINI_URL);
    static final int MAX_REQUEST_BYTES = 65536;

    static void serve(HttpExchange exchange, String file, String contentType) throws IOException {
        byte[] body = Files.readAllBytes(Path.of("web", file));
        var headers = exchange.getResponseHeaders();
        headers.set("Content-Type", contentType);
        headers.set("Cache-Control", "no-store");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Referrer-Policy", "no-referrer");
        String scriptAndStyle = file.equals("gateway.html")
                ? "script-src 'unsafe-inline'; style-src 'unsafe-inline'; "
                : "script-src 'self'; style-src 'self'; ";
        headers.set("Content-Security-Policy", "default-src 'none'; " + scriptAndStyle
                + "connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'");
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
    }

    static void compare(HttpExchange exchange) throws IOException {
        String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        if (contentType == null || !contentType.split(";", 2)[0].trim()
                .toLowerCase(Locale.ROOT).equals("application/json")) {
            Gateway.error(exchange, 415, "Send an application/json request");
            return;
        }
        if (!Gateway.budget() || !Gateway.slots.tryAcquire()) {
            Gateway.error(exchange, 429, "Playground is busy. Try again shortly.");
            return;
        }
        try {
            byte[] raw = exchange.getRequestBody().readNBytes(MAX_REQUEST_BYTES + 1);
            if (raw.length > MAX_REQUEST_BYTES) {
                Gateway.error(exchange, 413, "Request too large");
                return;
            }
            Map<String, Object> body = Json.obj(Json.parse(new String(raw, StandardCharsets.UTF_8)));
            if (!FIELDS.containsAll(body.keySet())) throw new IllegalArgumentException();
            String provider = Json.str(body.get("provider"));
            String model = Json.str(body.get("model")).strip();
            String prompt = Json.str(body.get("prompt"));
            String key = body.containsKey("api_key") ? Json.str(body.get("api_key")).strip() : "";
            if (!validModel(provider, model)
                    || prompt.isBlank() || prompt.length() > 8000
                    || (!Gateway.mock && !validKey(key))) {
                Gateway.error(exchange, 400, "Enter a supported provider, valid model ID, prompt and API key");
                return;
            }
            Gateway.Route route = route(provider, model, key);
            long start = System.nanoTime();
            try {
                Gateway.Reply reply = Gateway.call(route, List.of(Map.of("role", "user", "content", prompt)),
                        1024, true);
                Gateway.send(exchange, 200, Map.of("provider", provider, "model", model, "text", reply.text(),
                        "elapsed_ms", elapsed(start), "mock", Gateway.mock, "usage", reply.usage(),
                        "model_details", ModelCatalog.details(route, reply.usage())));
            } catch (Gateway.Failure failure) {
                Gateway.send(exchange, 502, Map.of("error", Map.of("message", message(failure.status),
                        "provider_status", failure.status), "elapsed_ms", elapsed(start)));
            }
        } finally {
            Gateway.slots.release();
        }
    }

    static boolean validModel(String provider, String model) {
        return ENDPOINTS.containsKey(provider) && model.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}");
    }

    static boolean validKey(String key) {
        return key.matches("[!-~]{1,1024}");
    }

    static Gateway.Route route(String provider, String model, String key) {
        return new Gateway.Route(provider + "/" + model, Gateway.mock ? "mock" : provider,
                model, ENDPOINTS.get(provider), Gateway.mock ? "" : key);
    }

    private static long elapsed(long start) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }

    private static String message(int status) {
        return switch (status) {
            case 400, 422 -> "Provider rejected the request. Check the model ID and its input limits.";
            case 401, 403 -> "Provider denied access. Check the API key and model permissions.";
            case 404 -> "Provider could not find the requested model.";
            case 429 -> "Provider rate or quota limit reached.";
            default -> "Provider could not return a text response. Try again or choose another model.";
        };
    }
}
