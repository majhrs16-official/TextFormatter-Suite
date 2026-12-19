# example-extension — Example Extension Implementation

> **Purpose**: Demonstrates how to implement a TextFormatter Suite extension using `extension-api`.

---

## 1. Responsibilities

- **Example extension** — extends `ExtensionModule` and implements the `Extension` callbacks
- **Shows best practices** — lifecycle, config, service access

---

## 2. Non-Responsibilities

- **No production features** — example only

---

## 3. Dependencies

| Dependency | Type | Reason |
|------------|------|--------|
| `extension-api` | Compile | Extension interfaces |

---

## 4. Consumers

| Consumer | Usage |
|----------|-------|
| — (leaf) | Example only |

---

## 5. Main Components

| Component | Role |
|-----------|------|
| `ExampleExtension` | Extends `ExtensionModule`; declared as `ModuleActivator` in `META-INF/services` |

---

## 6. Data Flow

```text
ModuleHost.activate(example-extension.jar)
         ↓
ServiceLoader loads ExampleExtension as ModuleActivator
         ↓
ExampleExtension.onEnable(context)
         ↓
Access the neutral extension context
         ↓
Register listeners, commands, etc.
```

---

## 7. Entry Points

| Entry Point | Location | Called By |
|-------------|----------|-----------|
| `ExampleExtension` | `ExampleExtension.java` | `ModuleHost` (`ModuleActivator` SPI) |

---

## 8. Exploration Path

```
1. ExampleExtension.java          → Extension implementation
2. META-INF/services/...ModuleActivator → Runtime entry point
3. extension-api/Extension.java   → Interface being implemented
```

---

## 9. Related Modules

- [extension-api](../../packages/extension-api/README.md) — API being implemented
- [host](../../core/pipeline/README.md) — neutral pipeline via context
- [host-bukkit](../../host/bukkit/README.md) / [host-fabric](../../host/fabric/README.md) — Extension hosts