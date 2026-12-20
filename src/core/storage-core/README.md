# storage-core — neutral configuration contract

> **Purpose**: define the canonical configuration model, module-owned section and
> schema contracts, validation helpers, reload semantics and persistence ports.
> It contains no YAML, JSON, filesystem codec or platform code.

---

## 1. Responsibilities

- **`api.config` contract** — `ConfigRegistry`, `ConfigSection`, `ConfigValue`,
  `ConfigRegistration`, `ConfigConflictException`, `ConfigVersion` and
  `ConfigVersionException`: modules declare and withdraw their own sections,
  defaults, schema and validator. `core-api` re-exposes this contract via its
  `api` dependency so modules keep importing `me.majhrs16.suite.api.config`.
- **Canonical document** — `ConfigDocument` is immutable and limited to maps
  with non-empty string keys, lists, strings, booleans, `Long`, finite `Double`
  and `null`. Non-representable types fail explicitly with `StorageException`.
- **Decoded result** — `DecodedDocument` carries the canonical document plus the
  source-only YAML constructs (comments, anchors/aliases, tags) that JSON
  cannot represent.
- **Persistence ports** — `StorageCodec` (one format), `StorageService`
  (installation backend and module views) and `ConfigStorage` (module keys,
  read, reload, atomic write, export and import). Keys are logical names
  without extension, for example `channels/chat.global`.
- **Format selection contract** — `StorageFormat` recognizes `yaml` (`.yml`) and
  `json` (`.json`); unknown or missing values fail explicitly.

## 2. Non-Responsibilities

- No YAML/JSON parser or serializer; those live in `storage`.
- No platform types or logging backend.
- No module schema or default values; each module owns them.

## 3. Dependencies

| Dependency | Type | Reason |
|------------|------|--------|
| *(none)* | — | Pure JDK contract module |

## 4. Consumers

| Consumer | Usage |
|----------|-------|
| `core-api` | Exposes `api.config` to every module via `api project(':src:storage-core')` |
| `storage` | Implements `StorageCodec`, `StorageService` and `ConfigStorage` |
| `suite-runtime` | Publishes `StorageService` to module contexts |
| Feature modules | Read and write their canonical keys through `ConfigStorage` |

## 5. Contract guarantees

- A missing file, invalid format, unknown backend, foreign-format sibling or
  non-portable value never degrades to an empty value or a fallback.
- Reload replaces the cached document only after a valid decode.
- Writes are prepared as a temporary file by `storage` and committed atomically;
  the port contract keeps that responsibility out of feature modules.
- Module code never knows the active file extension.

## 6. Verification

```bash
./gradlew :src:storage-core:test --no-daemon
```
