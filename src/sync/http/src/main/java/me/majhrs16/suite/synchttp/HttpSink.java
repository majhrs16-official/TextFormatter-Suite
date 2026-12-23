package me.majhrs16.suite.synchttp;

import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.message.MessageOrigin;
import me.majhrs16.suite.api.security.Secret;
import me.majhrs16.suite.api.spi.SyncListener;
import me.majhrs16.suite.api.spi.SyncConnector;
import me.majhrs16.suite.api.sync.ActionKind;
import me.majhrs16.suite.api.sync.Principal;
import me.majhrs16.suite.api.sync.SyncActionSpec;
import me.majhrs16.suite.api.sync.SyncCall;
import me.majhrs16.suite.api.sync.SyncParamSpec;
import me.majhrs16.suite.api.sync.SyncResult;
import me.majhrs16.suite.api.sync.SyncSurface;
import me.majhrs16.suite.api.sync.SyncValueType;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * HTTP edge connector: pushes outbound messages to a webhook URL and exposes
 * a local {@code POST} endpoint that feeds inbound messages to the engine
 * through {@link SyncListener}.
 * <p>
 * Security: Limits inbound body size to prevent DoS via large payloads.
 * Supports Bearer token and HMAC-SHA256 authentication.
 * </p>
 */
public final class HttpSink implements SyncConnector {

    @Override
    public DeliverySemantics deliverySemantics() {
        return DeliverySemantics.AT_LEAST_ONCE;
    }

    @Override
    public Ordering ordering() {
        return Ordering.PER_CHANNEL;
    }

    private static final int MAX_BODY_BYTES = 1024 * 1024; // 1MB limit
    private static final int MAX_REPLAY_WINDOW_SECONDS = 300; // 5 minutes for replay protection

    private static final String WEBHOOK_SEND = "webhook.send";
    private static final String ENDPOINT_INFO = "endpoint.info";
    private static final Set<String> NATIVE_ACTIONS = Set.of(WEBHOOK_SEND, ENDPOINT_INFO);
    private static final Set<String> ALLOWED_METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");
    private static final Set<String> RESTRICTED_HEADERS = Set.of(
        "connection", "content-length", "expect", "host", "transfer-encoding", "upgrade");
    private static final SyncSurface SURFACE = buildSurface();

    private final URI outboundUri;
    private final int inboundPort;
    private final String inboundPath;
    private final String bindAddress;
    private final Secret authToken;
    private final Secret hmacSecret;
    private volatile SyncListener listener;
    private volatile HttpServer server;
    private volatile HttpClient client;
    private volatile ThreadPoolExecutor executor;
    private volatile boolean closed;
    private final ConcurrentHashMap<String, Long> recentNonces = new ConcurrentHashMap<>();

    public HttpSink(String outboundUrl, int inboundPort, String inboundPath, String bindAddress, String authToken, String hmacSecret) {
        this.outboundUri = URI.create(Objects.requireNonNull(outboundUrl, "outboundUrl"));
        this.inboundPort = inboundPort;
        this.inboundPath = inboundPath == null ? "/hook" : inboundPath;
        this.bindAddress = bindAddress == null ? "127.0.0.1" : bindAddress;
        this.authToken = Secret.ofNullable(authToken);
        this.hmacSecret = Secret.ofNullable(hmacSecret);
        this.client = newClient();
        this.executor = newExecutor();
    }

    private static HttpClient newClient() {
        return HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    }

    // Bounded executor for HTTP server (prevents thread exhaustion)
    private static ThreadPoolExecutor newExecutor() {
        return new ThreadPoolExecutor(
            4, 16, 60L, TimeUnit.SECONDS,
            new java.util.concurrent.LinkedBlockingQueue<>(100),
            r -> {
                Thread t = new Thread(r, "http-sink-worker");
                t.setDaemon(true);
                return t;
            },
            new ThreadPoolExecutor.AbortPolicy()
        );
    }

    @Override
    public String name() {
        return "http";
    }

    @Override
    public SyncSurface surface() {
        return SURFACE;
    }

    /**
     * Executes the least common multiple through the default implementation and
     * the HTTP-native actions through this sink.
     *
     * <p>Native actions require a {@link Principal.Program};
     * {@link Principal.Official} only reaches the LCM. A stopped sink rejects
     * both native actions instead of touching the network.</p>
     */
    @Override
    public SyncResult invoke(SyncCall call) {
        Objects.requireNonNull(call, "call");
        if (!name().equals(call.backend()) || !NATIVE_ACTIONS.contains(call.action())) {
            return SyncConnector.super.invoke(call);
        }
        if (call.principal() instanceof Principal.Official) {
            return new SyncResult.Denied(
                "Principal.Official may only invoke the least common multiple");
        }
        if (client == null) {
            return new SyncResult.HostFailure("http sink is stopped");
        }
        if (ENDPOINT_INFO.equals(call.action())) {
            return new SyncResult.Ok(endpointInfo());
        }
        try {
            return map(execute(methodOf(call), payloadOf(call), headersOf(call)));
        } catch (IllegalArgumentException invalid) {
            return new SyncResult.InvalidArgument(invalid.getMessage());
        } catch (JSONException invalidJson) {
            return new SyncResult.InvalidArgument(describe(invalidJson));
        } catch (HttpTimeoutException timeout) {
            return new SyncResult.Timeout(describe(timeout));
        } catch (IOException failure) {
            return new SyncResult.HostFailure(describe(failure));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new SyncResult.HostFailure("interrupted while calling the webhook");
        }
    }

    /** @return the actual bound inbound port once started (0 = ephemeral). */
    public int inboundPort() {
        return server != null
            ? server.getAddress().getPort()
            : inboundPort;
    }

    @Override
    public synchronized void start() throws IOException {
        if (closed) {
            throw new IOException("http sink is closed");
        }
        if (server != null) {
            return;
        }
        // stop() releases both resources so module deactivation is clean; a
        // bus restart must recreate them instead of reusing a closed client.
        if (client == null) {
            client = newClient();
        }
        if (executor == null || executor.isShutdown()) {
            executor = newExecutor();
        }
        HttpServer created = HttpServer.create(new InetSocketAddress(bindAddress, inboundPort), 0);
        created.createContext(inboundPath, this::handleInbound);
        // Use bounded executor to prevent thread exhaustion (DOS-1)
        created.setExecutor(executor);
        created.start();
        server = created;
    }

    @Override
    public synchronized void stop() {
        HttpServer current = server;
        server = null;
        if (current != null) {
            current.stop(0);
        }
        // Shutdown executor gracefully
        ThreadPoolExecutor currentExecutor = executor;
        executor = null;
        if (currentExecutor != null) {
            currentExecutor.shutdown();
            try {
                if (!currentExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                    currentExecutor.shutdownNow();
                }
            } catch (InterruptedException e) {
                currentExecutor.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
        // HttpClient owns a selector thread; close it so module deactivation is
        // clean and the classloader can be released.
        HttpClient currentClient = client;
        client = null;
        if (currentClient != null) {
            currentClient.close();
        }
    }

    /**
     * Terminal release on module deactivation: stops the server and clears the
     * credential buffers. A closed sink cannot start again.
     */
    @Override
    public synchronized void close() {
        closed = true;
        stop();
        authToken.close();
        hmacSecret.close();
    }

    @Override
    public void send(Message message) throws IOException, InterruptedException {
        String body = me.majhrs16.suite.transport.MessageCodec.toJson(message).toString();
        HttpResponse<String> response = execute("POST", body, Map.of());
        if (response.statusCode() >= 400) {
            throw new IOException("webhook HTTP " + response.statusCode());
        }
    }

    /**
     * Posts a JSON body to the configured webhook.
     *
     * @param method  HTTP method, normalized by the caller
     * @param json    serialized payload
     * @param headers extra request headers (empty for the LCM path)
     * @return the raw response, including non-2xx statuses
     * @throws IOException when the sink is stopped or the network fails
     */
    private HttpResponse<String> execute(
            String method, String json, Map<String, String> headers)
            throws IOException, InterruptedException {
        HttpClient current = client;
        if (current == null) {
            throw new IOException("http sink is stopped");
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder(outboundUri)
            .timeout(Duration.ofSeconds(10));
        String contentType = "application/json";
        for (Map.Entry<String, String> header : headers.entrySet()) {
            if ("content-type".equalsIgnoreCase(header.getKey())) {
                contentType = header.getValue();
            } else {
                builder.header(header.getKey(), header.getValue());
            }
        }
        HttpRequest request = builder
            .header("Content-Type", contentType)
            .method(method, HttpRequest.BodyPublishers.ofString(json))
            .build();
        return current.send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Override
    public void setListener(SyncListener listener) {
        this.listener = listener;
    }

    private void handleInbound(HttpExchange exchange) throws IOException {
        try {
            if (!"POST".equals(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(405, -1);
                return;
            }
            
            // Require Content-Type: application/json
            String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
            if (contentType == null || !contentType.startsWith("application/json")) {
                exchange.sendResponseHeaders(415, -1); // Unsupported Media Type
                return;
            }
            
            // Check Content-Length header if present
            String contentLengthHeader = exchange.getRequestHeaders().getFirst("Content-Length");
            if (contentLengthHeader != null) {
                try {
                    long contentLength = Long.parseLong(contentLengthHeader);
                    if (contentLength > MAX_BODY_BYTES) {
                        exchange.sendResponseHeaders(413, -1); // Payload Too Large
                        return;
                    }
                } catch (NumberFormatException ignored) {
                    // Invalid Content-Length, will be caught by streaming limit
                }
            }
            
            // Read body with size limit (once, for both HMAC verification and JSON parsing)
            String body = readLimitedBody(exchange.getRequestBody(), MAX_BODY_BYTES);
            
            // Authentication check (now with body for HMAC)
            if (!authenticate(exchange, body)) {
                exchange.sendResponseHeaders(401, -1); // Unauthorized
                return;
            }
            
            // Replay protection: check nonce/timestamp
            if (!checkReplayProtection(exchange, body)) {
                exchange.sendResponseHeaders(409, -1); // Conflict (replay)
                return;
            }
            
            SyncListener current = listener;
            if (current == null) {
                exchange.sendResponseHeaders(503, -1);
                return;
            }
            Message decoded;
            try {
                decoded = me.majhrs16.suite.transport.MessageCodec.fromJson(body);
            } catch (RuntimeException invalid) {
                exchange.sendResponseHeaders(400, -1);
                return;
            }
            String sourceServer = exchange.getRequestHeaders().getFirst("X-Source-Server");
            if (sourceServer != null && sourceServer.isBlank()) {
                sourceServer = null;
            }
            Message inbound = decoded.withOrigin(
                new MessageOrigin(name(), decoded.id(), sourceServer));
            SyncResult result = current.onMessage(this, inbound);
            if (result == null) {
                result = new SyncResult.HostFailure(
                    "inbound listener returned no result");
            }
            exchange.sendResponseHeaders(statusFor(result), -1);
        } finally {
            exchange.close();
        }
    }

    private static int statusFor(SyncResult result) {
        if (result.isOk()) {
            return 200;
        }
        if (result instanceof SyncResult.Denied) {
            return 403;
        }
        if (result instanceof SyncResult.InvalidArgument) {
            return 400;
        }
        if (result instanceof SyncResult.NotFound) {
            return 404;
        }
        if (result instanceof SyncResult.Unsupported) {
            return 501;
        }
        if (result instanceof SyncResult.Conflict) {
            return 409;
        }
        if (result instanceof SyncResult.RateLimited) {
            return 429;
        }
        if (result instanceof SyncResult.Timeout) {
            return 504;
        }
        return 503;
    }
    
    private boolean authenticate(HttpExchange exchange, String body) {
        // If no auth configured, allow only localhost
        if (!authToken.isPresent() && !hmacSecret.isPresent()) {
            String remoteAddr = exchange.getRemoteAddress().getAddress().getHostAddress();
            return "127.0.0.1".equals(remoteAddr) || "::1".equals(remoteAddr);
        }
        
        // Check Bearer token
        String authHeader = exchange.getRequestHeaders().getFirst("Authorization");
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            String token = authHeader.substring(7);
            if (authToken.matches(token)) {
                return true;
            }
        }
        
        // Check HMAC signature
        if (hmacSecret.isPresent()) {
            String signature = exchange.getRequestHeaders().getFirst("X-Signature");
            String timestamp = exchange.getRequestHeaders().getFirst("X-Timestamp");
            String nonce = exchange.getRequestHeaders().getFirst("X-Nonce");
            
            if (signature != null && timestamp != null && nonce != null) {
                try {
                    long ts = Long.parseLong(timestamp);
                    long now = Instant.now().getEpochSecond();
                    if (Math.abs(now - ts) > MAX_REPLAY_WINDOW_SECONDS) {
                        return false; // Timestamp too old/future
                    }
                    
                    // HMAC covers: nonce + timestamp + body (FIX: body included for integrity)
                    String expectedSig = computeHmac(hmacSecret, nonce + timestamp + body);
                    if (Secret.constantTimeEquals(expectedSig, signature)) {
                        return true;
                    }
                } catch (Exception ignored) {
                    return false;
                }
            }
            return false;
        }
        // Explicit return for compiler
        return false;
    }

    private String computeHmac(Secret secret, String data) {
        byte[] dataBytes = data.getBytes(StandardCharsets.UTF_8);
        try {
            return secret.applyBytes(keyBytes -> {
                try {
                    javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
                    mac.init(new javax.crypto.spec.SecretKeySpec(keyBytes, "HmacSHA256"));
                    byte[] hash = mac.doFinal(dataBytes);
                    StringBuilder hex = new StringBuilder();
                    for (byte b : hash) {
                        hex.append(String.format("%02x", b));
                    }
                    return hex.toString();
                } catch (Exception e) {
                    throw new IllegalStateException("Failed to compute HMAC", e);
                }
            });
        } finally {
            Arrays.fill(dataBytes, (byte) 0);
        }
    }
    
    private boolean checkReplayProtection(HttpExchange exchange, String body) {
        String nonce = exchange.getRequestHeaders().getFirst("X-Nonce");
        String timestamp = exchange.getRequestHeaders().getFirst("X-Timestamp");
        
        if (nonce != null && timestamp != null) {
            try {
                long ts = Long.parseLong(timestamp);
                long now = Instant.now().getEpochSecond();
                if (Math.abs(now - ts) > MAX_REPLAY_WINDOW_SECONDS) {
                    return false;
                }
                
                // Check if nonce was recently used
                String key = nonce + ":" + timestamp;
                Long previous = recentNonces.putIfAbsent(key, Instant.now().toEpochMilli());
                if (previous != null) {
                    return false; // Nonce already used
                }
                
                // Clean old nonces periodically
                if (recentNonces.size() > 10000) {
                    long cutoff = Instant.now().toEpochMilli() - (MAX_REPLAY_WINDOW_SECONDS * 1000L);
                    recentNonces.entrySet().removeIf(e -> e.getValue() < cutoff);
                }
                
                return true;
            } catch (NumberFormatException ignored) {
                return false;
            }
        }
        
        // If no nonce/timestamp provided:
        // - If auth is configured (token or HMAC), require nonce/timestamp for replay protection
        // - If no auth configured (localhost only), allow without nonce/timestamp
        return !authToken.isPresent() && !hmacSecret.isPresent();
    }
    
    private String readLimitedBody(InputStream inputStream, int maxBytes) throws IOException {
        byte[] buffer = new byte[8192];
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        int totalRead = 0;
        int read;
        while ((read = inputStream.read(buffer)) != -1) {
            totalRead += read;
            if (totalRead > maxBytes) {
                throw new IOException("Body size exceeds maximum allowed: " + maxBytes + " bytes");
            }
            baos.write(buffer, 0, read);
        }
        return baos.toString(StandardCharsets.UTF_8);
    }

    private static SyncSurface buildSurface() {
        SyncSurface lcm = SyncSurface.lcm("http", SyncSurface.CURRENT_CONTRACT_VERSION);
        Set<SyncActionSpec> actions = new LinkedHashSet<>(lcm.actions());
        actions.add(new SyncActionSpec(
            WEBHOOK_SEND,
            ActionKind.WRITE,
            List.of(
                SyncParamSpec.required("payload", SyncValueType.OBJECT),
                SyncParamSpec.optional("method", SyncValueType.STRING),
                SyncParamSpec.secret("headers", SyncValueType.OBJECT, false)),
            null,
            false,
            15_000));
        actions.add(new SyncActionSpec(
            ENDPOINT_INFO,
            ActionKind.READ,
            List.of(),
            SyncParamSpec.optional("info", SyncValueType.OBJECT),
            true,
            5_000));
        return new SyncSurface("http", SyncSurface.CURRENT_CONTRACT_VERSION, actions);
    }

    /**
     * Reads the neutral {@code OBJECT} payload and serializes it as the JSON
     * body of the webhook.
     */
    private static String payloadOf(SyncCall call) {
        Object value = call.args().get("payload");
        if (!(value instanceof Map<?, ?> payload)) {
            throw new IllegalArgumentException("'payload' must be an object map");
        }
        JSONObject json = new JSONObject();
        for (Map.Entry<?, ?> entry : payload.entrySet()) {
            if (!(entry.getKey() instanceof String key) || key.isBlank()) {
                throw new IllegalArgumentException("'payload' keys must be non-blank strings");
            }
            json.put(key, JSONObject.wrap(entry.getValue()));
        }
        return json.toString();
    }

    private static String methodOf(SyncCall call) {
        Object value = call.args().get("method");
        if (value == null) {
            return "POST";
        }
        if (!(value instanceof String raw) || raw.isBlank()) {
            throw new IllegalArgumentException(
                "'method' must be one of " + ALLOWED_METHODS);
        }
        String method = raw.trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_METHODS.contains(method)) {
            throw new IllegalArgumentException(
                "'method' must be one of " + ALLOWED_METHODS);
        }
        return method;
    }

    private static Map<String, String> headersOf(SyncCall call) {
        Object value = call.args().get("headers");
        if (value == null) {
            return Map.of();
        }
        if (!(value instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException(
                "'headers' must be an object of string values");
        }
        Map<String, String> headers = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String name) || name.isBlank()) {
                throw new IllegalArgumentException(
                    "'headers' names must be non-blank strings");
            }
            if (!name.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+")) {
                throw new IllegalArgumentException(
                    "'headers' contains an invalid header name: " + name);
            }
            String lower = name.toLowerCase(Locale.ROOT);
            if (RESTRICTED_HEADERS.contains(lower)) {
                throw new IllegalArgumentException(
                    "'headers' must not set restricted header: " + name);
            }
            if (!(entry.getValue() instanceof String headerValue) || headerValue.isBlank()) {
                throw new IllegalArgumentException(
                    "'headers." + name + "' must be a non-blank string");
            }
            if (headerValue.indexOf('\r') >= 0 || headerValue.indexOf('\n') >= 0) {
                throw new IllegalArgumentException(
                    "'headers." + name + "' must not contain line breaks");
            }
            for (String existing : headers.keySet()) {
                if (existing.equalsIgnoreCase(name)) {
                    throw new IllegalArgumentException(
                        "'headers' contains duplicate header names");
                }
            }
            headers.put(name, headerValue);
        }
        return headers;
    }

    /**
     * Maps an HTTP status to an explicit result. A 2xx response is success;
     * every other status is classified instead of throwing, so the caller sees
     * why the webhook rejected the call.
     */
    private static SyncResult map(HttpResponse<String> response) {
        int status = response.statusCode();
        if (status >= 200 && status < 300) {
            return new SyncResult.Ok(null);
        }
        return switch (status) {
            case 400 -> new SyncResult.InvalidArgument(
                "webhook rejected the payload (HTTP 400)");
            case 401, 403 -> new SyncResult.HostFailure(
                "webhook denied the request (HTTP " + status + ")");
            case 404 -> new SyncResult.NotFound("webhook endpoint not found (HTTP 404)");
            case 409 -> new SyncResult.Conflict("webhook reported a conflict (HTTP 409)");
            case 429 -> new SyncResult.RateLimited(retryAfterMillis(response));
            default -> new SyncResult.HostFailure("webhook HTTP " + status);
        };
    }

    /** @return {@code Retry-After} in milliseconds; {@code 0} when absent or not numeric */
    private static long retryAfterMillis(HttpResponse<String> response) {
        Optional<String> header = response.headers().firstValue("Retry-After");
        if (header.isEmpty()) {
            return 0;
        }
        try {
            long seconds = Long.parseLong(header.get().trim());
            return seconds > 0 ? seconds * 1000 : 0;
        } catch (NumberFormatException notSeconds) {
            return 0;
        }
    }

    /**
     * Describes the local endpoint and the outbound target without exposing
     * secrets: no token, no HMAC secret, no URL path or query.
     */
    private Map<String, Object> endpointInfo() {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("name", name());
        info.put("inboundBind", bindAddress);
        info.put("inboundPort", inboundPort());
        info.put("inboundPath", inboundPath);
        info.put("inboundRunning", server != null);
        info.put("inboundAuthRequired", authToken.isPresent() || hmacSecret.isPresent());
        info.put("inboundHmacEnabled", hmacSecret.isPresent());
        info.put("outboundScheme", outboundUri.getScheme());
        info.put("outboundHost", outboundUri.getHost());
        info.put("outboundPort", outboundUri.getPort());
        return info;
    }

    private static String describe(Exception failure) {
        String message = failure.getMessage();
        return message == null || message.isBlank()
            ? failure.getClass().getSimpleName()
            : failure.getClass().getSimpleName() + ": " + message;
    }
}
