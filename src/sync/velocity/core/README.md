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

## Pruebas

```sh
export JAVA_HOME=/opt/javac/x64/21
./gradlew :src:sync-velocity-core:test --no-daemon
```

Incluye golden bytes, mutaciones de cabecera/payload/HMAC, replay, skew,
oversized, envelopes estrictos, dedup multi-mundo, reintentos, reservas
atómicas, rollback, cola llena, expiración de `RESULT` y shutdown.

## Límites

La hexagonalidad exige que este módulo no importe `com.velocitypowered`,
Bukkit, Fabric ni la VM. La entrega local y el sink `velocity` pertenecen a las
fases de host y cliente; no se implementan aquí. La fase 3 (`host-velocity`) ya
expone los puertos neutrales y el transporte real; la federación no se declara
operativa hasta completar las fases 4–6 de la especificación.
