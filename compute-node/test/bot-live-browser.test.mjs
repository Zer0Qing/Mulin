import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { createMuseNodeServer } from '../server.mjs';

const token = 'offline-task-browser-test';
const origin = 'https://approved.test';
const key = () => crypto.generateKeyPairSync('ec', { namedCurve: 'prime256v1' });

function identity() {
  const pair = key();
  const der = pair.publicKey.export({ format: 'der', type: 'spki' });
  return {
    fingerprint: crypto.createHash('sha256').update(der).digest('hex'),
    sign(request) {
      const payload = JSON.stringify(request);
      const signature = crypto.sign('sha256', Buffer.from('muse-bot-live-v1\n' + payload), pair.privateKey);
      return { payload, key: der.toString('base64'), signature: signature.toString('base64') };
    },
  };
}

async function fixture(t, browserOnly = true) {
  const homeDir = await fs.mkdtemp(path.join(os.tmpdir(), 'muse-bot-live-test-'));
  const phone = identity();
  const otherPhone = identity();
  const app = createMuseNodeServer({
    homeDir, token, browserProfilesEnabled: browserOnly,
    botLiveOrigins: [origin], botLiveDeviceKeys: [phone.fingerprint, otherPhone.fingerprint],
  });
  const { port } = await app.start(0);
  t.after(async () => {
    await app.stop();
    await fs.rm(homeDir, { recursive: true, force: true });
  });
  const base = 'http://127.0.0.1:' + port;
  const grant = {
    leaseId: crypto.randomUUID(), approvalId: crypto.randomUUID(), nodeId: 'paired-node', origin,
    planVersion: 50, planControlSequence: 5, expiresAt: Date.now() + 60_000,
    binding: {
      taskId: 'task', botId: 'bot', originSessionId: 'session', requestMessageId: 'message',
      runId: 'run', revision: 3, spaceId: 'space', generation: 4,
    },
  };
  const request = (command, sequence, overrides = {}) => ({
    protocol: 1, epoch: app.botLiveEpoch, id: crypto.randomUUID(), command, grant,
    sequence, issuedAt: Date.now(), ...overrides,
  });
  const http = async (pathname, body, authenticated = true) => {
    const headers = { 'Content-Type': 'application/json' };
    if (authenticated) headers.Authorization = 'Bearer ' + token;
    const response = await fetch(base + pathname, {
      headers, method: body ? 'POST' : 'GET', body: body ? JSON.stringify(body) : undefined,
    });
    return { status: response.status, body: await response.json() };
  };
  const send = (command, signer = phone) => http('/browser/task/v1', signer.sign(command));
  return { app, phone, otherPhone, grant, request, http, send };
}

test('dedicated node requires pairing and an independently enrolled native key', async (t) => {
  const f = await fixture(t);
  const open = f.request('open', 0);
  const unsigned = { payload: JSON.stringify(open) };
  assert.equal((await f.http('/browser/task/v1', f.phone.sign(open), false)).status, 401);
  assert.equal((await f.http('/browser/task/v1', unsigned)).status, 403);
  assert.equal((await f.send(open, identity())).status, 403);
  assert.equal((await f.http('/health')).body.botLiveBrowserProtocol, 1);
  assert.equal((await f.http('/exec', {})).status, 403);
  assert.equal((await f.send({ ...open, epoch: crypto.randomUUID() })).status, 409);
  assert.equal((await f.send({ ...open, issuedAt: Date.now() - 30_000 })).status, 409);
  assert.equal((await f.send({ ...open, grant: { ...f.grant, origin: 'https://different.test' } })).status, 409);
  assert.equal((await f.send(f.request('prepare', 0))).status, 200);
  assert.equal(f.app.botLiveLeases.size, 0);
  const accepted = await f.send(open);
  assert.equal(accepted.status, 200);
  assert.equal(accepted.body.sequence, 0);
  assert.equal(accepted.body.lastCommandId, open.id);
  assert.equal((await f.send(f.request('status', 0), f.otherPhone)).status, 404);
  assert.equal((await f.send(f.request('open', 0, {
    grant: { ...f.grant, leaseId: crypto.randomUUID(), approvalId: crypto.randomUUID() },
  }))).status, 409);
  for (const [field, value] of Object.entries(f.grant.binding)) {
    const binding = { ...f.grant.binding, [field]: typeof value === 'number' ? value + 1 : value + '-old' };
    assert.equal((await f.send(f.request('takeover', 0, { grant: { ...f.grant, binding } }))).status, 404);
  }
  const planChanged = { ...f.grant, planVersion: f.grant.planVersion + 1 };
  assert.equal((await f.send(f.request('read', 0, { grant: planChanged }))).status, 404);
});

test('normal compute node never enables browser leases even with task configuration', async (t) => {
  const f = await fixture(t, false);
  assert.equal((await f.http('/health')).body.botLiveBrowserProtocol, 0);
  assert.equal((await f.send(f.request('open', 0))).status, 403);
});

test('takeover and return are exclusive and only acknowledged after desktop closure', async (t) => {
  const f = await fixture(t);
  const driverCalls = [];
  let closeDesktop;
  let closingEntered;
  const closing = new Promise((resolve) => { closingEntered = resolve; });
  f.app.openBotLiveBrowser = async (lease, manual) => {
    driverCalls.push(manual);
    lease.browser = {
      close: () => manual ? new Promise((resolve) => {
        closeDesktop = resolve;
        closingEntered();
      }) : Promise.resolve(),
    };
    return 200;
  };
  await f.send(f.request('open', 0));
  const read = f.request('read', 0);
  assert.equal((await f.send(read)).body.pageStatus, 200);
  assert.equal((await f.send(read)).body.lastCommandId, read.id);
  assert.deepEqual(driverCalls, [false]);
  assert.equal((await f.send(f.request('takeover', 0))).status, 409);
  const takeover = await f.send(f.request('takeover', 1));
  assert.equal(takeover.body.phase, 'human');
  assert.equal((await f.send(f.request('evaluate', 2, { script: 'forbidden' }))).status, 409);
  assert.equal((await f.send(f.request('read', 2))).status, 409);
  const returning = f.request('return', 2);
  const returningResponse = f.send(returning);
  await Promise.race([closing, returningResponse.then(() => assert.fail('Returned before desktop closure'))]);
  const lease = f.app.botLiveLeases.get(f.grant.leaseId);
  assert.equal(lease.phase, 'stopping');
  closeDesktop();
  const returned = await returningResponse;
  assert.equal(returned.body.phase, 'agent');
  assert.equal(returned.body.lastCommandId, returning.id);
  assert.equal(returned.body.pageStatus, 0);
  assert.equal((await f.send(f.request('status', 2))).body.lastCommandId, returning.id);
  assert.equal((await f.send(f.request('read', 2))).status, 409);
  assert.equal((await f.send(f.request('read', 3))).body.pageStatus, 200);
  assert.deepEqual(driverCalls, [false, true, false]);
  assert.equal((await f.send(f.request('cancel', 4))).body.phase, 'cancelled');
});

test('lost desktop heartbeat and lease expiry require a fresh explicit decision', async (t) => {
  t.mock.timers.enable({ apis: ['Date'], now: Date.now() });
  const f = await fixture(t);
  let closed = false;
  f.app.openBotLiveBrowser = async (lease) => {
    lease.browser = { close: async () => { closed = true; } };
    return 200;
  };
  await f.send(f.request('open', 0));
  await f.send(f.request('takeover', 0));
  const lease = f.app.botLiveLeases.get(f.grant.leaseId);
  lease.desktopUntil = Date.now() - 1;
  assert.equal((await f.send(f.request('alive', 1))).status, 409);
  assert.equal(closed, true);
  assert.equal((await f.send(f.request('status', 1))).body.phase, 'paused');
  assert.equal((await f.send(f.request('return', 2))).status, 409);
  t.mock.timers.tick(f.grant.expiresAt - Date.now() + 1);
  const receipt = await f.send(f.request('status', 2));
  assert.equal(receipt.body.phase, 'expired');
  assert.equal((await f.send(f.request('read', receipt.body.sequence))).status, 409);
});

test('offline driver exercises the real origin gate and keeps browser data out of replies', async (t) => {
  const f = await fixture(t);
  let blockSocket;
  let intercept;
  const checked = [];
  let destroyed = false;
  const simulate = async (method, url, status = 200) => {
    const record = { method, url, fetched: false, aborted: false, fulfilled: null };
    checked.push(record);
    await intercept({
      request: () => ({ method: () => method, url: () => url, isNavigationRequest: () => true }),
      abort: async () => { record.aborted = true; },
      fetch: async (options) => {
        assert.equal(options.maxRedirects, 0);
        record.fetched = true;
        return {
          status: () => status, headers: () => ({ 'set-cookie': 'synthetic-private-cookie' }),
          dispose: async () => {},
        };
      },
      fulfill: async (result) => { record.fulfilled = result; },
    });
  };
  f.app.loadPlaywright = async () => ({
    chromium: { launch: async (opts) => {
      assert.equal(opts.chromiumSandbox, true);
      assert.equal(opts.headless, true);
      return {
        close: async () => { destroyed = true; },
        newContext: async (contextOptions) => {
          assert.equal(contextOptions.acceptDownloads, false);
          assert.equal(contextOptions.javaScriptEnabled, false);
          assert.equal(contextOptions.serviceWorkers, 'block');
          assert.equal(contextOptions.storageState, undefined);
          return {
            on() {},
            async routeWebSocket(_, handler) { blockSocket = handler; },
            async route(_, handler) { intercept = handler; },
            newPage: async () => ({
              url: () => origin + '/',
              goto: async (url) => {
                let closed = false;
                await blockSocket({ close: async () => { closed = true; } });
                assert.equal(closed, true);
                await simulate('GET', 'https://unapproved.test/');
                await simulate('POST', origin + '/');
                await simulate('GET', origin + '/extra');
                await simulate('GET', origin + '/', 302);
                await simulate('GET', url);
                return { status: () => 200 };
              },
            }),
          };
        },
      };
    } },
  });
  await f.send(f.request('open', 0));
  const result = await f.send(f.request('read', 0));
  assert.equal(result.body.phase, 'agent');
  assert.equal(result.body.pageStatus, 200);
  assert.equal(destroyed, true);
  assert.deepEqual(checked.map((r) => r.fetched), [false, false, false, true, true]);
  assert.deepEqual(checked.map((r) => r.aborted), [true, true, true, true, false]);
  assert.deepEqual(checked.at(-1).fulfilled, { status: 200, body: '' });
  assert.doesNotMatch(JSON.stringify(result.body), /cookie|jpeg|payload|password/i);
});
