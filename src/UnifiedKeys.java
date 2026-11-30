import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

final class UnifiedKeys {
    private static final String PREFIX = "ugw_";
    private static final int NONCE_BYTES = 12;
    private static final int TTL_SECONDS = 3600;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final SecretKeySpec PROCESS_KEY = new SecretKeySpec(randomBytes(32), "AES");
    private static final byte[] PURPOSE = "unified-gateway-key-v1".getBytes(StandardCharsets.UTF_8);

    static void issue(HttpExchange exchange) throws IOException {
        String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        if (contentType == null || !contentType.split(";", 2)[0].trim().equalsIgnoreCase("application/json")) {
            Gateway.error(exchange, 415, "Send an application/json request");
            return;
        }
        if (!Gateway.budget() || !Gateway.slots.tryAcquire()) {
            Gateway.error(exchange, 429, "Gateway is busy. Try again shortly.");
            return;
        }
        try {
            byte[] body = exchange.getRequestBody().readNBytes(8193);
            if (body.length > 8192) {
                Gateway.error(exchange, 413, "Request too large");
                return;
            }
            var entries = Json.arr(Json.parse(new String(body, StandardCharsets.UTF_8)));
            if (entries.isEmpty() || entries.size() > 3) throw new IllegalArgumentException();
            var credentials = new ArrayList<Map<String, String>>();
            var models = new ArrayList<String>();
            var providers = new HashSet<String>();
            for (Object entry : entries) {
                var fields = Json.obj(entry);
                if (!Set.of("provider", "model", "api_key").containsAll(fields.keySet())) {
                    throw new IllegalArgumentException();
                }
                String provider = Json.str(fields.get("provider"));
                String model = Json.str(fields.get("model")).strip();
                String key = Gateway.mock ? "" : Json.str(fields.get("api_key")).strip();
                if (!providers.add(provider) || !Comparison.validModel(provider, model)
                        || (!Gateway.mock && !Comparison.validKey(key))) {
                    throw new IllegalArgumentException();
                }
                credentials.add(Map.of("provider", provider, "model", model, "api_key", key));
                models.add(provider + "/" + model);
            }
            long expires = Instant.now().getEpochSecond() + TTL_SECONDS;
            byte[] nonce = randomBytes(NONCE_BYTES);
            byte[] sealed = cipher(Cipher.ENCRYPT_MODE, nonce).doFinal(
                    Json.write(Map.of("expires", expires, "routes", credentials)).getBytes(StandardCharsets.UTF_8));
            byte[] token = ByteBuffer.allocate(nonce.length + sealed.length).put(nonce).put(sealed).array();
            Gateway.send(exchange, 201, Map.of("api_key", PREFIX + Base64.getUrlEncoder()
                    .withoutPadding().encodeToString(token), "expires_at", expires, "models", models));
        } catch (GeneralSecurityException e) {
            Gateway.error(exchange, 500, "Could not create a unified key");
        } finally {
            Gateway.slots.release();
        }
    }

    static Map<String, Gateway.Route> authenticate(HttpExchange exchange) {
        String header = exchange.getRequestHeaders().getFirst("Authorization");
        String bearerPrefix = "Bearer " + PREFIX;
        if (header == null || !header.startsWith(bearerPrefix) || header.length() > 10000) return null;
        try {
            String encoded = header.substring(bearerPrefix.length());
            byte[] token = Base64.getUrlDecoder().decode(encoded);
            if (token.length <= NONCE_BYTES + 16
                    || !Base64.getUrlEncoder().withoutPadding().encodeToString(token).equals(encoded)) return null;
            byte[] nonce = new byte[NONCE_BYTES];
            ByteBuffer.wrap(token).get(nonce);
            byte[] payload = cipher(Cipher.DECRYPT_MODE, nonce).doFinal(token, NONCE_BYTES, token.length - NONCE_BYTES);
            var decoded = Json.obj(Json.parse(new String(payload, StandardCharsets.UTF_8)));
            if (((Number) decoded.get("expires")).longValue() <= Instant.now().getEpochSecond()) return null;
            var routes = new LinkedHashMap<String, Gateway.Route>();
            for (Object entry : Json.arr(decoded.get("routes"))) {
                var fields = Json.obj(entry);
                var route = Comparison.route(Json.str(fields.get("provider")), Json.str(fields.get("model")),
                        Json.str(fields.get("api_key")));
                routes.put(route.alias(), route);
            }
            return routes;
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return null;
        }
    }

    private static Cipher cipher(int mode, byte[] nonce) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, PROCESS_KEY, new GCMParameterSpec(128, nonce));
        cipher.updateAAD(PURPOSE);
        return cipher;
    }

    private static byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        RANDOM.nextBytes(bytes);
        return bytes;
    }
}
