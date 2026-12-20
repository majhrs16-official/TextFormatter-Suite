# sync-velocity-core

Núcleo neutral de la federación Velocity (ADR-039). No contiene sink, activador
ni SDK de plataforma; los roles `sync-velocity-proxy` y `sync-velocity-client`
lo consumen en la capa de integración.

## Contenido

- `VelocityFrameCodec`: frame binario `TSV1`, payload UTF-8 estricto, límites
  de 16 KiB, HMAC-SHA-256, timestamp y nonce contra replay.
- `VelocityEnvelopes`: cuerpos tipados `REGISTER`…`RESULT_ACK`, validación
  estricta de campos, UUID, límites, listas de mundos y tipos de mensaje.
- `VelocityJson`: parser JSON estricto con profundidad máxima 16, sin claves
  duplicadas ni números no enteros.
- `VelocityDedupStore` y `VelocityKeys`: TTL acotado sin desalojo de entradas
  vivas; claves que distinguen `(origin, messageId, targetWorld)` y mundo nulo.
- `VelocityRetryPolicy`/`VelocityRetryTracker`: backoff exponencial con jitter
  acotado, límite de intentos y ventana de reintentos.
- `VelocityDeliveryLedger`: reserva, commit y rollback atómicos de plazas de
  cola y resultados; ack/expiración de `RESULT`.
- `VelocitySessionCatalog`: sesión única por servidor, revisiones monótonas de catálogo y
  `WORLD_REPORT` sobre snapshot cargado.
- `VelocityRoutes`: canal exacto, sin comodines ni default; destinos explícitos.
- `VelocityProxyEngine`: rol proxy completo (sesiones, catálogo, preflight
  `WORLD_QUERY`, fan-out, reserva, `DELIVER`, `RESULT`/`RESULT_ACK`, reintentos
  y métricas) sobre `VelocityProxyTransport`.
- `VelocityClientEngine`: rol backend (registro/catálogo, dedup multi-mundo,
  cola acotada, revalidación de mundo, entrega con `MessageDispatch`,
  `ACK`/`NACK`, `RESULT`/`RESULT_ACK` y shutdown/restart explícitos).
- `VelocityProxyConfig`, `VelocityClientConfig`, `VelocitySecurityConfig`:
  parseo YAML estricto con `config-version: 1.0`, duraciones estrictas, secreto
  exclusivamente por `secret-env` o `secret-file` (`Secret` cerrado al apagar).

## Pruebas

```sh
export JAVA_HOME=/opt/javac/x64/21
./gradlew :src:sync-velocity-core:test --no-daemon
```

Incluye golden bytes, mutaciones de cabecera/payload/HMAC, replay, skew,
oversized, envelopes estrictos, dedup multi-mundo, reintentos, reservas
atómicas, rollback, cola llena, expiración de `RESULT`, shutdown, configuración
estricta/secretos y casos de integración proxy↔dos backends con transporte
fake (rutas, multi-mundo, mundo desconocido con `WORLD_QUERY`, NACK explícito
en `DOWN` y re-registro tras `start()`).

## Límites

La hexagonalidad exige que este módulo no importe `com.velocitypowered`,
Bukkit, Fabric ni la VM. Los roles `sync-velocity-proxy` y
`sync-velocity-client` publican los motores/servicios; los hosts
`host-velocity`, `sync-bukkit` y `sync-fabric` aportan transporte y directorio
de mundos. El E2E real con Velocity/Paper/Fabric no se declara verde antes de
`1.0.0`; el límite de dedup en memoria tras reinicio del receptor se documenta
como garantía no exactly-once de v1.
