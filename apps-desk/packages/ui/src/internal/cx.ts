type ClassPart = string | false | null | undefined;

export function cx(...parts: readonly ClassPart[]): string {
  return parts.filter((part): part is string => typeof part === 'string' && part !== '').join(' ');
}
