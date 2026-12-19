# Ejemplos v3 (`iflow-32`)

Corpus de referencia para el ensamblador v3. Cada ejemplo es un `PROGRAM` completo que se
compone con el firmware de referencia y se valida como un `FLOWROM` v3.

## Estructura

| Ruta | Contenido |
|---|---|
| `firmware.flowasm` | BIOS + BOOT + KERNEL. Carga un único `PROGRAM` en `0x02500000` y lo ejecuta en modo usuario. |
| `programs/*.flowasm` | Programas de ejemplo. Cada archivo contiene solo la sección `.program.<nombre>`. |
| `build.js` | Compone firmware + programa, ensambla, valida, comprueba determinismo y paridad. |

`firmware.flowasm` se extrajo del fixture probado `program-loader.flowasm`. El programa
`programs/loader.flowasm` es el `PROGRAM` exacto de ese fixture: el script verifica que
`build/loader.rom` sea byte a byte igual a
`src/packages/iflow/32/src/test/resources/rom/v3/program-loader.rom`.

## Build

```bash
cd tools/iflow-compiler
npm run build
node examples/v3/build.js
```

Salida en `examples/v3/build/`:

```text
firmware.rom
data-bss.rom
hello.rom
loader.rom
message-id.rom
route-drop.rom
route-log.rom
```

`--check` ensambla y valida en memoria sin escribir archivos:

```bash
node examples/v3/build.js --check
```

El script ensambla cada ROM dos veces y compara los bytes. Si `loader.rom` no coincide con el
fixture, falla con el primer byte distinto. No hay caché ni rutas alternativas.

## Validación

`iflow-val` valida el contenedor completo (cabecera, TOC, hashes, PRG3, capacidades y permisos):

```bash
node dist/validate-cli.js examples/v3/build/route-log.rom -v
node dist/validate-cli.js examples/v3/build/route-log.rom --json
```

## Ejemplos

| Programa | Demuestra |
|---|---|
| `hello.flowasm` | Entrada en modo usuario y salida por `ECALL`, sin capacidades ni HOST. |
| `message-id.flowasm` | `HOST MESSAGE_ID` con capacidad `iflow.message.id` y buffer en la pila de usuario. |
| `route-log.flowasm` | `MESSAGE_ID` + `ROUTE_DECISION(LOG)` con mapa TLV. |
| `route-drop.flowasm` | `MESSAGE_ID` + `ROUTE_DECISION(DROP)` con mapa TLV. |
| `data-bss.flowasm` | `.data` inicializado, `.bss` zero-filled y acceso a datos desde el programa. |
| `loader.flowasm` | Programa de paridad del fixture `program-loader.rom`. |

## Contrato del loader de referencia

- Un único `PROGRAM` en `0x02500000`.
- `memSize <= 0x10000`; código R/X/U y datos/bss R/W/U.
- Pila de usuario en `0x02600000`.
- Capacidades declaradas con `.capability`; el loader las valida contra el contrato.
- El programa termina con `ECALL`; el vector de usuario registra la causa y detiene la máquina.

El firmware es un loader de referencia para ejemplos y pruebas, no un sistema operativo
general. Para ensamblar un ejemplo directamente sin el script, concatena las fuentes:

```bash
cat examples/v3/firmware.flowasm examples/v3/programs/hello.flowasm > /tmp/hello.flowasm
node dist/cli.js /tmp/hello.flowasm -f iflow-32 -o /tmp/hello.rom
```
