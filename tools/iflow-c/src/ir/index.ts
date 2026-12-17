/** Public IR surface. */

export { IrBuilder } from './builder';
export { lowerTranslationUnit, type LowerResult } from './lower';
export { optimizeModule, type OptimizationLevel } from './optimize';
export { verifyModule } from './verify';
export type * from './ir';
