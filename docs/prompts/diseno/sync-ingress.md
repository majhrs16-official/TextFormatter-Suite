# Ingreso sync y origen común

> **Estado:** diseño aprobado (2026-12-19), sin implementar. ADR-045, enmienda ADR-036/ADR-039.

## Base existente

`SyncBus` ya es bidireccional: `SyncSink.setListener(SyncListener)`,
`SyncBus.setInboundListener(...)` y `SyncListener.onMessage(SyncSink, Message)` reciben eventos de
Discord, Telegram, HTTP, WebSocket, Socket y otros conectores. No se crea una segunda dirección ni un
nuevo bus de ingreso.

La deuda es hacer explícito y uniforme el contrato de **ingreso**: origen, exclusión del emisor,
dedup, ACK, entrega local y anti-eco. El nombre `SyncSink` puede quedar obsoleto para conectores
bidireccionales; evaluar `SyncEndpoint` en el ADR de renombrado, sin alias.

## Flujo normativo

1. Un conector recibe un evento externo y construye `Message` con
   `MessageOrigin(sinkBackend, remoteMessageId, sourceServer)` (campos aplicables según plataforma).
2. El ingreso entra al mismo pipeline `route -> format -> sync` mediante dispatch explícito; no usa
   `SyncBus.deliver()` como atajo.
3. En el stage terminal, el sink de `origin.sinkBackend()` queda excluido. Se usa entrega dirigida
   con lista explícita y no vacía de destinos efectivos; una lista vacía es fallo, nunca éxito.
4. Escribir en el chat local de Minecraft es entrega local/plataforma, no reemisión a otro sink de
   salida. `outputs` sigue decidiendo solo egress; no decide si un ingreso se entrega localmente.
5. Dedup y ACK se evalúan por capacidad y origen. Como mínimo:
   `(origin, remoteMessageId, targetWorld)` cuando exista mundo destino; sin mundo se conserva el
   alcance explícito del backend. Un `Message.id` local no sustituye la identidad remota.
6. Un fallo de autenticación, destino inexistente, backend local ausente, pipeline no listo o error
   de entrega produce fallo/NACK explícito; el éxito local no se declara por un fan-out parcial.

## Criterios de aceptación

Tests de ingreso de cada tipo de conector con `MessageOrigin` preservado; supresión del sink de
origen en planes heredado y declarado; ausencia de dedup global que suprima mundos distintos; lista
vacía como fallo; entrega local forzada; NACK por backend local ausente o fallo; no reenvío al
origen; `Ordering.NONE` sin promesa FIFO. La federación Velocity de ADR-039 es un caso de este
contrato, no una excepción.
