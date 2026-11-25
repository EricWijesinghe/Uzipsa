/** Every failed call: `status` 0 with code `network` or `timeout` when no answer came back. Screens branch on `code`. */
export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
  ) {
    super(`${status} ${code}`);
    this.name = 'ApiError';
  }

  /** Reads the server's `{error:{code}}` body; anything else keeps the HTTP status as the code. */
  static from(status: number, body: unknown): ApiError {
    const code =
      typeof body === 'object' && body !== null ? (body as { error?: { code?: unknown } }).error?.code : undefined;
    return new ApiError(status, typeof code === 'string' ? code : `http_${status}`);
  }
}

export const isApiError = (e: unknown, code?: string): e is ApiError =>
  e instanceof ApiError && (code === undefined || e.code === code);
