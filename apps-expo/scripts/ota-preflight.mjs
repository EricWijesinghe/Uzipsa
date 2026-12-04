// CI only (.github/workflows/app-update.yml), before anything is exported: checks the inputs and the GitHub "store"
// environment, names every missing or wrong value and where it goes (docs/store/ota.md), then writes the public
// certificate to certs/updates.pem for app.config.ts. Node built-ins only; the private key is read from the
// environment and never written or printed.
//
// Usage: node scripts/ota-preflight.mjs <cert-out>
//   env CHANNEL, RUNTIME, API_BASE, CERT (variable UPDATES_CERT_PEM), UPDATES_PRIVATE_KEY (secret),
//   KEY_AS_VARIABLE ("true" when UPDATES_PRIVATE_KEY was also saved as a plain variable).
import { X509Certificate, createPrivateKey, createPublicKey } from 'node:crypto';
import { appendFileSync, mkdirSync, writeFileSync } from 'node:fs';
import { dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const WHERE = 'GitHub → Settings → Environments → store';
const DOC = 'docs/store/ota.md';

/** Returns { problems, certPem, fingerprint }; problems is empty when the run may go on. */
export function preflight(env) {
  const problems = [];
  if (env.KEY_AS_VARIABLE === 'true')
    problems.push(
      `UPDATES_PRIVATE_KEY is saved as a variable, which anyone with read access sees: delete that variable and keep it only under Environment secrets (${WHERE}), then make a new key pair (${DOC} §5)`,
    );
  if (!/^[a-z0-9][a-z0-9._-]{0,63}$/.test(env.CHANNEL ?? ''))
    problems.push('channel: lowercase letters, digits, . _ - only (apps that send none ask for "default")');
  if (!/^[!-~]{1,256}$/.test(env.RUNTIME ?? ''))
    problems.push("runtime_version: the store build's, copied from its EAS build page (no spaces)");

  // Same form the sign step passes to ota-bundle.mjs ("${EXPO_PUBLIC_API_BASE%/}"): no trim, one trailing / dropped.
  const base = (env.API_BASE ?? '').replace(/\/$/, '');
  if (!base.trim())
    problems.push(
      `API_BASE is empty: add the Environment variable API_BASE (${WHERE}) = the server address the store build was made with, e.g. https://uzipsa.co.kr`,
    );
  else if (!/^https:\/\/[^/\s]+$/.test(base))
    problems.push(`API_BASE must be https://host with no path or spaces, not ${JSON.stringify(base)}`);

  const certPem = (env.CERT ?? '').replace(/\r/g, '').trim();
  const keyPem = (env.UPDATES_PRIVATE_KEY ?? '').trim();
  if (!certPem)
    problems.push(
      `UPDATES_CERT_PEM is empty: add the Environment variable UPDATES_CERT_PEM (${WHERE}) = the whole certificate.pem the store build carries (${DOC} §3)`,
    );
  if (!keyPem)
    problems.push(
      `UPDATES_PRIVATE_KEY is empty: add the Environment secret UPDATES_PRIVATE_KEY (${WHERE}) = the whole private-key.pem of that certificate (${DOC} §3)`,
    );

  let cert;
  if (certPem) {
    try {
      cert = new X509Certificate(certPem);
    } catch {
      problems.push(
        'UPDATES_CERT_PEM is not a PEM certificate: paste the whole file, from -----BEGIN CERTIFICATE----- to -----END CERTIFICATE-----',
      );
    }
  }
  let key;
  if (keyPem) {
    try {
      key = createPrivateKey(keyPem);
    } catch {
      problems.push(
        'UPDATES_PRIVATE_KEY is not an unencrypted PEM private key: paste the whole private-key.pem, from -----BEGIN to -----END',
      );
    }
  }
  // Apps refuse an update signed by any other key than the one of their certificate.
  if (cert && key) {
    const der = (k) => k.export({ type: 'spki', format: 'der' });
    if (!der(cert.publicKey).equals(der(createPublicKey(key))))
      problems.push(
        `UPDATES_PRIVATE_KEY is not the key of UPDATES_CERT_PEM: both must be the pair the store build was made with (${DOC} §2)`,
      );
  }
  return { problems, certPem, fingerprint: cert?.fingerprint256 };
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const out = process.argv[2];
  if (!out) {
    console.error('usage: node scripts/ota-preflight.mjs <cert-out>');
    process.exit(2);
  }
  const { problems, certPem, fingerprint } = preflight(process.env);
  if (problems.length) {
    for (const p of problems) console.log(`::error title=app-update setup::${p}`);
    process.exit(1);
  }
  mkdirSync(dirname(out), { recursive: true });
  writeFileSync(out, `${certPem}\n`);
  const line = `certificate SHA-256 ${fingerprint}`;
  console.log(line);
  // The owner compares it with the one in docs/store/ota.md: the certificate installed apps trust.
  if (process.env.GITHUB_STEP_SUMMARY) appendFileSync(process.env.GITHUB_STEP_SUMMARY, `- ${line}\n`);
}
