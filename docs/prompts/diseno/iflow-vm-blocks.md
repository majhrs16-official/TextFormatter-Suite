# iFlow: bloques de VM, separación de la suite y BIOS/XIP

> **Estado:** diseño aprobado (2026-12-19), sin implementar. ADR-040 y ADR-041. No modifica el
> contrato vigente de ADR-037/ADR-038 hasta que la implementación por fases lo valide.

## Bloques de hardware

La VM se organiza en bloques reales con responsabilidad, estado y contrato propios, al estilo de una
estructura de hardware VHL, sin simular ciclos ni CPI salvo ADR futuro:

- ejecución/CPU y archivo de registros;
- decodificación y operaciones/ALU;
- contexto de ejecución y pila;
- memoria, MMU/TLB y MMIO;
- bus/dispositivos, timer, IRQ y watchdog;
- firmware/ROM, loader y arranque.

Cada bloque tiene interfaz estrecha y pruebas de contrato propias. Solo se separan bloques con estado
o responsabilidad real; no se crean cajas decorativas. `iflow-16` e `iflow-32` conservan sus bloques
específicos; los componentes compartidos deben ser neutrales y probados (ADR-038).

La integración con TextFormatter —servicios `HOST`, políticas, mensajes, sync y configuración— vive
en una capa separada. La VM no importa tipos de la suite y la suite no conoce clases internas de la
VM. El hardware/VM debe poder probarse sin levantar el runtime de la suite.

## BIOS separado de ROM y XIP

Nueva ADR (ADR-041) define, antes de implementar:

- modelo de amenaza de direccionamiento indirecto a BIOS y qué garantiza realmente la separación;
- regiones físicas/virtuales separadas para BIOS y ROM de programas, permisos y puntos de entrada;
- ejecución XIP: fetch desde ROM, alineación, permisos, caché/coherencia, ausencia de escritura y
  limpieza al cambiar de política/unidad;
- formato/versión nuevos que rechacen el layout anterior sin lector doble ni migración en runtime;
- compatibilidad o divergencia explícita entre `iflow-16` e `iflow-32`.

## Criterios de aceptación

Tests unitarios por bloque, pruebas de integración de la VM sin suite, límites de MMU/MMIO/XIP,
rechazo de ROM/layout antiguo, accesos inválidos a BIOS/ROM y gate verde. Hasta entonces, el
contrato vigente sigue siendo ADR-037/ADR-038.
