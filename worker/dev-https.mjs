import { spawnSync } from 'node:child_process';
import { existsSync } from 'node:fs';

const tls = '../../handycam/.gradle/telemetry-local';
const key = tls + '/loopback-key.pem';
const cert = tls + '/loopback.pem';
if (!existsSync(key) || !existsSync(cert)) {
  console.error(`Expected loopback-key.pem and loopback.pem in ${tls}. See worker/README.md.`);
  process.exit(1);
}

const args = [
  process.env.npm_execpath, 'run', 'dev', '--', '--local', '--port', '8787',
  '--local-protocol', 'https', '--https-key-path', key, '--https-cert-path', cert,
];
if (!existsSync('.dev.vars') && existsSync('.env.production')) {
  console.warn('Using .env.production for PostHog. Local events are excluded from statistics.');
  args.push('--env-file', '.env.production');
}
const result = spawnSync(process.execPath, args, { stdio: 'inherit' });
if (result.error) throw result.error;
process.exitCode = result.status ?? 1;
