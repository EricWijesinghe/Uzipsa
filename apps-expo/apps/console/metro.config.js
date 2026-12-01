// Expo's Metro defaults (monorepo aware) plus the console's build variants (variants.js): sections a variant leaves
// out, and browser-only modules on iOS and Android, resolve to their stand-ins under src/stubs.
const fs = require('node:fs');
const { getDefaultConfig } = require('expo/metro-config');

const { stubFor, variantOf } = require('./variants');

const config = getDefaultConfig(__dirname);
const variant = variantOf(process.env);
const upstream = config.resolver.resolveRequest;

config.resolver.resolveRequest = (context, moduleName, platform) => {
  const res = (upstream ?? context.resolveRequest)(context, moduleName, platform);
  if (res.type !== 'sourceFile') return res;
  const stub = stubFor(res.filePath, variant, platform, __dirname, fs.existsSync);
  return stub ? { type: 'sourceFile', filePath: stub } : res;
};

module.exports = config;
