// EAS cloud build hook (eas-build-pre-install: runs before npm install and before prebuild, where the expo-updates
// plugin reads the certificate; post-install would run only after prebuild): certs/ is not in git, so the install's
// public OTA certificate arrives as the EAS file variable UPDATES_CERT_FILE and is copied to the relative path
// UPDATES_CERT that app.config.ts hands to expo-updates. Needs only node built-ins (node_modules is not there yet).
// Without the file variable it does nothing; a store build then stops in app.config.ts or in the expo-updates plugin
// with a clear message.
const fs = require('node:fs');
const path = require('node:path');

const from = process.env.UPDATES_CERT_FILE;
const to = process.env.UPDATES_CERT;
if (from && to) {
  if (path.isAbsolute(to)) throw new Error('UPDATES_CERT must be relative to apps/customer');
  fs.mkdirSync(path.dirname(to), { recursive: true });
  // LF line ends: a certificate written on Windows would otherwise carry CR characters into Expo.plist.
  fs.writeFileSync(to, fs.readFileSync(from, 'utf8').replace(/\r\n/g, '\n'));
  process.stdout.write(`OTA certificate copied to ${to}\n`);
}
