export type Variant = 'web' | 'developer' | 'staff' | 'admin';
export declare const VARIANTS: readonly Variant[];
export declare const WEB_ONLY: readonly string[];
export declare function variantOf(env: Record<string, string | undefined>): Variant;
export declare function stubbedSections(variant: Variant): readonly string[];
export declare function stubFor(
  filePath: string,
  variant: Variant,
  platform: string | null,
  root: string,
  exists: (path: string) => boolean,
): string | null;
