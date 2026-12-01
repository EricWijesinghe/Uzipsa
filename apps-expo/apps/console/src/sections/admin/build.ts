// Whether admin-only screens are in this build. The staff native build resolves src/sections/admin to src/stubs/admin
// (metro.config.js), where this is false and the marker is empty; the CI bundle check looks for the marker.

export const ADMIN_BUILD = true;
export const ADMIN_MARK = '__ADMIN_ONLY__';
