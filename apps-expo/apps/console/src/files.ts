// Browser file helpers: the console is a web app, so the page's own file picker and download link do the job
// without a native picker package.

/** Opens the file picker; resolves with the picked file. Closing the picker without a file never resolves. */
export function pickFile(accept: string): Promise<File> {
  return new Promise((resolve) => {
    const input = document.createElement('input');
    input.type = 'file';
    input.accept = accept;
    input.onchange = () => {
      const file = input.files?.[0];
      if (file) resolve(file);
    };
    input.click();
  });
}

/** A revoke right after the click can cancel the download in some browsers; the key copy downloads only once. */
const REVOKE_AFTER_MS = 60_000;

/** Saves bytes as a file download (CSV exports, the key copy). */
export function saveBlob(blob: Blob, name: string): void {
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = name;
  a.click();
  setTimeout(() => URL.revokeObjectURL(url), REVOKE_AFTER_MS);
}
