import test from 'node:test';
import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import crypto from 'node:crypto';
import fs from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { pairingShortCode, readLocalPairingShortCode } from '../server.mjs';

// 合成测试材料：与手机端 NodePairingIdentityTest 使用同一向量，不含任何真实节点数据。
const TOKEN = '0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef';
const FP_HEX = 'ab'.repeat(32);
const SERVER = fileURLToPath(new URL('../server.mjs', import.meta.url));
const CERT_PEM = `-----BEGIN CERTIFICATE-----
MIIBGjCBwqADAgECAghhnB6e5Hty1jAKBggqhkjOPQQDAjAUMRIwEAYDVQQDEwlt
dXNlLW5vZGUwHhcNMjYxMjE2MTkyOTUzWhcNMzYxMjE0MTkyOTUzWjAUMRIwEAYD
VQQDEwltdXNlLW5vZGUwWTATBgcqhkjOPQIBBggqhkjOPQMBBwNCAARF5ne4r2/O
BKZC++YETV4zz7rkFZUBSo/zQy6KtbvKi9g+g9fA9qVEm8G4H2aTXvVSMyHe4ZsN
KhyECDaOU4M9MAoGCCqGSM49BAMCA0cAMEQCIBSzR7t/ZLZtSBbZD9xx+s9Nm1cb
M6hTXT/N14TBKyx6AiByyb8hS+fIU/0S87b+zZlWCv7OiBQoEuzeb35HSyfBqA==
-----END CERTIFICATE-----
`;
const CERT_FP_HEX = crypto.createHash('sha256')
  .update(new crypto.X509Certificate(CERT_PEM).raw)
  .digest('hex');

function runCli(args, env = {}) {
  return new Promise((resolve) => {
    execFile(process.execPath, [SERVER, ...args], { env: { ...process.env, ...env } }, (error, stdout, stderr) => {
      resolve({ code: error ? (error.code ?? 1) : 0, stdout, stderr });
    });
  });
}

async function snapshotTree(root) {
  const entries = [];
  async function walk(dir) {
    for (const entry of (await fs.readdir(dir, { withFileTypes: true })).sort((a, b) => a.name.localeCompare(b.name))) {
      const full = path.join(dir, entry.name);
      entries.push(path.relative(root, full) + (entry.isDirectory() ? '/' : ''));
      if (entry.isDirectory()) await walk(full);
    }
  }
  await walk(root);
  return entries;
}

async function createSyntheticHome(t, { tls = true, cert = CERT_PEM, token = TOKEN } = {}) {
  const home = await fs.mkdtemp(path.join(os.tmpdir(), 'muse-pairing-code-'));
  t.after(() => fs.rm(home, { recursive: true, force: true }));
  const dataDir = path.join(home, '.muse-node');
  await fs.mkdir(path.join(dataDir, 'certs'), { recursive: true });
  await fs.writeFile(path.join(dataDir, 'node.json'), JSON.stringify({
    version: 1, port: 18765, bind: '0.0.0.0', packs: ['core'], tls, updatedAt: 1700000000,
  }));
  if (cert !== null) await fs.writeFile(path.join(dataDir, 'certs', 'cert.pem'), cert);
  if (token !== null) await fs.writeFile(path.join(dataDir, 'auth.token'), token, { mode: 0o600 });
  return home;
}

test('pairing short code matches the shared Kotlin/Node vector', () => {
  assert.equal(pairingShortCode(FP_HEX, TOKEN), '291-EAB');
  assert.match(pairingShortCode(FP_HEX, TOKEN), /^[0-9A-F]{3}-[0-9A-F]{3}$/);
});

test('pairing short code mismatches when identity changes', () => {
  const base = pairingShortCode(FP_HEX, TOKEN);
  assert.notEqual(pairingShortCode('cd'.repeat(32), TOKEN), base);
  assert.notEqual(pairingShortCode(FP_HEX, TOKEN.split('').reverse().join('')), base);
  assert.notEqual(pairingShortCode(FP_HEX, 'f'.repeat(64)), base);
  assert.equal(pairingShortCode(FP_HEX.toUpperCase(), TOKEN.toUpperCase()), base);
  assert.throws(() => pairingShortCode('not-a-fingerprint', TOKEN), { code: 'PAIRING_FINGERPRINT_INVALID' });
  assert.throws(() => pairingShortCode(FP_HEX, 'short'), { code: 'PAIRING_TOKEN_INVALID' });
});

test('--pairing-code prints only the short code from local DIRECT_TLS state and writes nothing', async (t) => {
  const home = await createSyntheticHome(t);
  const before = await snapshotTree(home);
  const result = await runCli(['--pairing-code', '--home', home]);
  assert.equal(result.code, 0);
  assert.equal(result.stdout, pairingShortCode(CERT_FP_HEX, TOKEN) + '\n');
  assert.equal(result.stderr, '');
  for (const secret of [TOKEN, CERT_FP_HEX, home, '18765', '0.0.0.0']) {
    assert.equal(result.stdout.includes(secret), false);
    assert.equal(result.stderr.includes(secret), false);
  }
  assert.deepEqual(await snapshotTree(home), before);
  await assert.rejects(fs.access(path.join(home, '.muse-node', 'logs')), { code: 'ENOENT' });
});

test('--pairing-code uses MUSE_NODE_HOME when --home is absent', async (t) => {
  const home = await createSyntheticHome(t);
  const result = await runCli(['--pairing-code'], { MUSE_NODE_HOME: home });
  assert.equal(result.code, 0);
  assert.equal(result.stdout, pairingShortCode(CERT_FP_HEX, TOKEN) + '\n');
  assert.equal(result.stderr, '');
});

test('--pairing-code fails closed without exposing secrets for non-DIRECT_TLS or missing state', async (t) => {
  const plain = await createSyntheticHome(t, { tls: false });
  const notTls = await runCli(['--pairing-code', '--home', plain]);
  assert.notEqual(notTls.code, 0);
  assert.equal(notTls.stdout, '');
  assert.match(notTls.stderr, /DIRECT_TLS is not enabled/);
  assert.equal(notTls.stderr.includes(TOKEN), false);
  assert.equal(notTls.stderr.includes(plain), false);

  const missingCert = await createSyntheticHome(t, { cert: null });
  const noCert = await runCli(['--pairing-code', '--home', missingCert]);
  assert.notEqual(noCert.code, 0);
  assert.equal(noCert.stdout, '');
  assert.match(noCert.stderr, /certificate is unavailable/);
  assert.equal(noCert.stderr.includes(missingCert), false);

  const badToken = await createSyntheticHome(t, { token: 'not-hex' });
  const invalidToken = await runCli(['--pairing-code', '--home', badToken]);
  assert.notEqual(invalidToken.code, 0);
  assert.equal(invalidToken.stdout, '');
  assert.match(invalidToken.stderr, /local pairing state is invalid/);
  assert.equal(invalidToken.stderr.includes('not-hex'), false);

  const emptyHome = await fs.mkdtemp(path.join(os.tmpdir(), 'muse-pairing-code-empty-'));
  t.after(() => fs.rm(emptyHome, { recursive: true, force: true }));
  const noConfig = await runCli(['--pairing-code', '--home', emptyHome]);
  assert.notEqual(noConfig.code, 0);
  assert.equal(noConfig.stdout, '');
  assert.match(noConfig.stderr, /configuration is unavailable/);
  assert.equal(noConfig.stderr.includes(emptyHome), false);
  assert.deepEqual(await snapshotTree(emptyHome), []);
});

test('readLocalPairingShortCode rejects invalid token characters without leaking them', async (t) => {
  const home = await createSyntheticHome(t, { token: 'z'.repeat(64) });
  await assert.rejects(readLocalPairingShortCode({ homeDir: home }), (error) => {
    assert.equal(error.code, 'PAIRING_TOKEN_INVALID');
    assert.equal(error.message.includes('zzzz'), false);
    return true;
  });
});
