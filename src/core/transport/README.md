# transport — Transport Abstraction & HTTP Implementation

> **Purpose**: Defines the `Transport` abstraction and provides `HttpTransport` implementation. Used by sync modules and translation providers for outbound HTTP communication. Uses `HttpURLConnection` (not `java.net.http.HttpClient`) to avoid module accessibility issues in plugin classloaders (Paper/Spigot).
>
> **Packaging**: `transport` is a `DEPENDENCY` package. The manager installs
> `manager/library/dependencies/transport.jar` and exposes it to modules that
> declare `transport@>=1.0.0`; it is not activated as a feature.

---

## 1. Responsibilities

- **Transport abstraction** — `Transport` interface: `get`, `get` with headers, `post`, `put`, `patch` and `delete`; HTTP failures carry `TransportException` with status code and body
- **HTTP transport** — `HttpTransport` implementation using `HttpURLConnection` (avoids `java.net.http.HttpClient` module accessibility issues in plugin classloaders)
- **SSRF Protection** — Validates URLs against private/internal address ranges (RFC 1918, RFC 3927, RFC 6598, loopback, multicast) using `InetAddress.getAllByName()` to prevent DNS rebinding attacks
- **Message codec** — `MessageCodec` interface for encoding/decoding messages
- **Configuration** — timeouts, headers, SSRF deny/allow lists via `HttpTransport` config

---

## 2. Non-Responsibilities

- **No business logic** — pure transport layer
- **No retry logic** — callers handle retries
- **No authentication** — callers add auth headers
- **No platform-specific code** — pure Java 11+ (`HttpURLConnection`)

---

## 3. Dependencies

| Dependency | Type | Reason |
|------------|------|--------|
| `core-api` | Compile | `Message` type for codec |
| `org.json` | Compile | JSON handling in `MessageCodec` (external library; final packaging is F8) |
| Manager `DEPENDENCY` store | Runtime | `library/dependencies/transport.jar` for package consumers |

---

## 4. Consumers

| Consumer | Usage |
|----------|-------|
| `sync-http` | `HttpTransport` for webhook delivery |
| `sync-socket` | `MessageCodec` for TCP/UDP framing |
| `sync-discord` | `MessageCodec` for Discord payload encoding |
| `gtranslate` | `HttpTransport` for Google API calls |
| `ltranslate` | `HttpTransport` for LibreTranslate API calls |

---

## 5. Main Components

| Component | Role |
|-----------|------|
| `Transport` | Interface: `get(url)`, `get(url, headers)`, `post(url, body)`, `post(url, headers, body)`, `put(url, headers, body)`, `patch(url, headers, body)`, `delete(url, headers)` |
| `HttpTransport` | `HttpURLConnection` implementation with SSRF protection, redirects and a 1 MB response cap |
| `TransportException` | `IOException` carrying the HTTP status code and response body |
| `MessageCodec` | Interface: `encode(Message) → bytes`, `decode(bytes) → Message` |
| `MessageCodec` (impl) | JSON-based codec for `Message` serialization |

---

## 6. Data Flow

```text
Caller (sync module, translation provider)
         ↓
HttpTransport.get/post/put/delete(url, ...)
         ↓
HttpURLConnection.openConnection() → configure timeouts, headers, SSRF validation
         ↓
If the method has a body: write it to the output stream
         ↓
Follow redirects manually (max 5) with SSRF validation on each redirect
         ↓
Read response → String; status >= 400 raises TransportException
         ↓
MessageCodec.decode() if needed
         ↓
Return to caller
```

> **SSRF Protection**: All URLs (initial + redirects) validated against deny patterns (private ranges, loopback, link-local, multicast). Uses `InetAddress.getAllByName()` to resolve all IPs and prevent DNS rebinding.

---

## 7. Entry Points

| Entry Point | Location | Called By |
|-------------|----------|-----------|
| `HttpTransport` constructor | `HttpTransport.java` | Sync modules, translation providers |
| `MessageCodec` implementations | `MessageCodec.java` | Same |

---

## 8. Extension Points

| Extension Point | How to Extend |
|-----------------|---------------|
| Custom `Transport` | Implement `Transport` (e.g., WebSocket, gRPC); `get(url, headers)`/`put`/`patch`/`delete` default to an explicit `UnsupportedOperationException` |
| Custom `MessageCodec` | Implement `MessageCodec` for different wire formats (Protobuf, etc.) |
| HTTP client config | Configure timeouts and SSRF behavior through the `HttpTransport` constructor |

---

## 9. Exploration Path

```
1. Transport.java                 → Transport interface
2. TransportException.java        → Typed HTTP failure
3. HttpTransport.java             → HTTP implementation
4. MessageCodec.java              → Codec interface
5. sync-http/HttpSink.java        → Usage example
6. gtranslate/GTranslate.java     → Usage example
```

---

## 10. Related Modules

- [core-api](../api/README.md) — `Message` type for codec
- [sync-http](../../sync/http/README.md) — Webhook sync sink
- [sync-socket](../../sync/socket/README.md) — TCP/UDP sync sinks
- [sync-discord](../../sync/discord/core/README.md) — Discord sync sink
- [gtranslate](../../packages/translation/gtranslate/README.md) — Google Translate
- [ltranslate](../../packages/translation/ltranslate/README.md) — LibreTranslate

---

## 11. Security Fixes (Audit 2026-09-28)

| Fix | Issue | Location |
|-----|-------|----------|
| **M-04** | HttpTransport issues fixed | `HttpTransport.readResponse()` — null-check `getErrorStream()`, preserve HTTP method on 307/308 redirects, 1MB response body limit, preserves newlines |
| **M-05** | SSRF IPv6 ULA (fc00::/7) covered | `HttpTransport` deny patterns — added `^fc[0-9a-f]:` and `^fd[0-9a-f]:`; `textformattersuite.http.deny` property now amplifies defaults instead of replacing |