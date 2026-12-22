# iflow-firewall — motor de reglas SpEL legacy

> **Purpose**: backend iFlow basado en reglas SpEL, restaurado desde el proyecto
> original. Es una implementación **independiente** y *deprecated*, no un shim
> ni un puente de compatibilidad.

---

## 1. Responsibilities

- Cargar la clave `rules` del almacenamiento del módulo `iflow-firewall`
  (`RuleConfigLoader`, `FirewallConfig`) con validación de esquema; el backend
  activo decide si el documento canónico es YAML o JSON.
- Evaluar reglas SpEL (`ExpressionEvaluator`, `RuleExpressionEvaluator`) y
  producir un `RuleGraph` navegable.
- Enrutar mensajes con `DefaultRouter` aplicando la política por receptor/emisor.
- Validar el grafo del editor (`RuleGraph`, `Rule`, `TransformOp`) sin ejecutarlo.

## 2. Non-responsibilities

- No es el motor por defecto ni la única superficie de políticas: el hub
  `iflow` selecciona el backend activo (ADR-032).
- No sustituye a `iflow-16`, `iflow-32` ni a `iflow-wasm`; los cuatro pueden estar instalados.
- No ejecuta el grafo de nodos del editor: el motor evalúa reglas SpEL.
- No contiene lógica de plataforma ni de entrega.

## 3. Dependencies

| Dependency | Type | Reason |
|------------|------|--------|
| `core-api` | Compile | `Router`, `Message`, `PolicyOutcome` |
| `spring-expression` | Compile | Evaluación SpEL |
| `jackson-databind` / `jackson-annotations` | Compile | Grafo de reglas |
| `adventure-text-minimessage` / `-serializer-plain` | Compile | Render de plantillas |
| `storage-core` | Compile | Lectura de `rules` vía `ConfigStorage` |
| `textformatter`, `kernel` | Test only | Fixtures de integración |

## 4. Configuration

```text
clave lógica: rules (módulo iflow-firewall)
ruta canónica: <data>/config/iflow-firewall/rules.yml | rules.json
```

La extensión la decide el backend activo en `config/storage/config.yml`. Todo
documento presente declara `config-version: 1.0`; un documento ausente o
inválido produce el fallback documentado del módulo con diagnóstico explícito.
La selección del motor vive en la clave `config` del módulo `iflow`:

```yaml
engine: iflow-firewall
fallback-on-unavailable: true
config-version: "1.0"
```

El hub consulta la disponibilidad de cada backend y aplica la prioridad
`iflow-firewall` → `iflow-16` → `iflow-wasm` cuando el configurado no está
disponible. No hay orden implícito por registro.

## 5. Main Components

| Component | Role |
|-----------|------|
| `IflowFirewallModule` / `IflowFirewallActivator` | Registro SPI y publicación de `IflowBackend` |
| `RuleConfigLoader` / `FirewallConfig` | Lectura y validación de la clave `rules` vía `ConfigStorage` |
| `RuleGraph` / `Rule` | Modelo del grafo y de una regla |
| `ExpressionEvaluator` | Evaluación SpEL con superficie controlada |
| `DefaultRouter` | Router del backend |

## 6. Verification

```bash
./gradlew :src:iflow-firewall:test --no-daemon
```
