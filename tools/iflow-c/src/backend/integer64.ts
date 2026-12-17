/**
 * Private 64-bit integer helper symbols selected by the backend.
 *
 * The routines themselves live in `libiflow` (`integer64-source.ts`) and are
 * compiled with the same frontend/lowering/backend pipeline as user code. The
 * backend only decides which private symbols a module needs and emits those
 * definitions on demand.
 */

export const INTEGER64_HELPERS = Object.freeze({
  multiply: '$iflow$mul64',
  unsignedDivide: '$iflow$udiv64',
  unsignedRemainder: '$iflow$umod64',
  divide: '$iflow$div64',
  remainder: '$iflow$mod64',
});

export type Integer64Helper = keyof typeof INTEGER64_HELPERS;
