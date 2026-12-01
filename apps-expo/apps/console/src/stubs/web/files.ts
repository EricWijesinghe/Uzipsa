// Native stand-in for src/files.ts (metro.config.js): the browser file picker and download link do not exist in the
// console apps; uploads and CSV exports stay in the web console.

import { ApiError } from '@uzipsa/api';

export function pickFile(_accept: string): Promise<File> {
  return Promise.reject(new ApiError(0, 'web_only'));
}

export function saveBlob(_blob: Blob, _name: string): void {
  throw new ApiError(0, 'web_only');
}
