import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { createMuseNodeServer } from '../server.mjs';

const TOKEN = 'collab-room-test-token';

function device() {
  const pair = crypto.generateKeyPairSync('ec', { namedCurve: 'prime256v1' });
  const der = pair.publicKey.export({ format: 'der', type: 'spki' });
  return {
    fingerprint: crypto.createHash('sha256').update(der).digest('hex'),
    envelope(request) {
      const payload = JSON.stringify(request);
      const signature = crypto.sign('sha256', Buffer.from('muse-collaboration-room-v1\n' + payload), pair.privateKey);
      return { payload, key: der.toString('base64'), signature: signature.toString('base64') };
    },
  };
}

async function harness(t, options = {}) {
  const homeDir = await fs.mkdtemp(path.join(os.tmpdir(), 'muse-collab-room-'));
  const start = async () => {
    const app = createMuseNodeServer({
      homeDir,
      token: TOKEN,
      packs: ['core'],
      logger: { info() {}, warn() {}, error() {} },
      ...options,
    });
    const address = await app.start(0);
    return { app, base: 'http://127.0.0.1:' + address.port };
  };
  const first = await start();
  t.after(async () => {
    await first.app.stop();
    await fs.rm(homeDir, { recursive: true, force: true, maxRetries: 10, retryDelay: 50 });
  });
  return { homeDir, base: first.base, app: first.app, restart: async () => {
    await first.app.stop();
    const next = await start();
    first.app = next.app;
    return next;
  } };
}

async function call(base, method, pathname, body, token = TOKEN) {
  const headers = {};
  if (token) headers.authorization = 'Bearer ' + token;
  let payload;
  if (body !== undefined) {
    headers['content-type'] = 'application/json';
    payload = JSON.stringify(body);
  }
  const response = await fetch(base + pathname, { method, headers, body: payload });
  const text = await response.text();
  let json = null;
  try {
    json = JSON.parse(text);
  } catch {
    json = null;
  }
  return { status: response.status, json };
}

function op(phone, request) {
  return phone.envelope({ protocol: 1, opId: crypto.randomUUID(), issuedAt: Date.now(), ...request });
}

test('collaboration rooms stay behind bearer and approved device signatures', async (t) => {
  const phone = device();
  const other = device();
  const { base } = await harness(t, { botLiveDeviceKeys: [phone.fingerprint] });

  assert.equal((await call(base, 'GET', '/collaboration/rooms', undefined, null)).status, 401);
  assert.equal((await call(base, 'POST', '/collaboration/rooms', {})).json.code, 'COLLAB_PROTOCOL');
  assert.equal((await call(base, 'POST', '/collaboration/rooms', other.envelope({ protocol: 1, opId: crypto.randomUUID(), title: 'x' }))).json.code, 'COLLAB_ROOM_IDENTITY');
  const forged = phone.envelope({ protocol: 1, opId: crypto.randomUUID(), title: 'x' });
  forged.signature = Buffer.from('bad-signature').toString('base64');
  assert.equal((await call(base, 'POST', '/collaboration/rooms', forged)).json.code, 'COLLAB_ROOM_IDENTITY');
  assert.equal((await call(base, 'POST', '/collaboration/rooms', phone.envelope({ protocol: 2, opId: crypto.randomUUID(), title: 'x' }))).json.code, 'COLLAB_PROTOCOL');
  assert.equal((await call(base, 'GET', '/collaboration/rooms')).json.rooms.length, 0);
});

test('room tasks enforce dependency, ownership, waiting and conflict retention', async (t) => {
  const phone = device();
  const tablet = device();
  const outsider = device();
  const { base } = await harness(t, { botLiveDeviceKeys: [phone.fingerprint, tablet.fingerprint, outsider.fingerprint] });

  const created = await call(base, 'POST', '/collaboration/rooms', op(phone, { type: 'create_room', title: '迁移资料', deviceName: '子奇的手机' }));
  assert.equal(created.status, 200);
  const roomId = created.json.room.roomId;
  assert.equal(created.json.room.members.length, 1);
  const roomPath = '/collaboration/rooms/' + roomId;

  const first = await call(base, 'POST', roomPath + '/ops', op(phone, { type: 'create_task', title: '整理素材', note: '只统计显式任务' }));
  const second = await call(base, 'POST', roomPath + '/ops', op(phone, { type: 'create_task', title: '复核引用', dependsOn: [first.json.taskId] }));
  assert.equal(second.status, 200);

  // Stale revision on a task claim is rejected with the fresh board.
  const staleClaim = await call(base, 'POST', roomPath + '/ops', op(phone, { type: 'claim', taskId: first.json.taskId, baseRevision: 99 }));
  assert.equal(staleClaim.status, 409);
  assert.equal(staleClaim.json.code, 'COLLAB_STALE');

  const blocked = await call(base, 'POST', roomPath + '/ops', op(tablet, { type: 'claim', taskId: second.json.taskId }));
  assert.equal(blocked.status, 409);
  assert.equal(blocked.json.code, 'COLLAB_DEPENDENCY');

  const claimFirst = await call(base, 'POST', roomPath + '/ops', op(phone, { type: 'claim', taskId: first.json.taskId }));
  assert.equal(claimFirst.json.room.tasks.find((task) => task.taskId === first.json.taskId).owner, phone.fingerprint);
  const progress = await call(base, 'POST', roomPath + '/ops', op(phone, { type: 'progress', taskId: first.json.taskId, progress: '已整理 2/3' }));
  assert.equal(progress.json.room.tasks.find((task) => task.taskId === first.json.taskId).status, 'in_progress');

  const notOwner = await call(base, 'POST', roomPath + '/ops', op(tablet, { type: 'progress', taskId: first.json.taskId, progress: '抢进度' }));
  assert.equal(notOwner.status, 409);
  assert.equal(notOwner.json.code, 'COLLAB_NOT_OWNER');

  const waiting = await call(base, 'POST', roomPath + '/ops', op(phone, { type: 'wait_user', taskId: first.json.taskId, reason: '需要确认资料来源' }));
  assert.equal(waiting.json.room.tasks.find((task) => task.taskId === first.json.taskId).status, 'waiting_user');
  const steal = await call(base, 'POST', roomPath + '/ops', op(tablet, { type: 'claim', taskId: first.json.taskId }));
  assert.equal(steal.json.code, 'COLLAB_WAITING_USER');

  const returned = await call(base, 'POST', roomPath + '/ops', op(phone, { type: 'return', taskId: first.json.taskId }));
  assert.equal(returned.json.room.tasks.find((task) => task.taskId === first.json.taskId).status, 'open');
  assert.equal(returned.json.room.tasks.find((task) => task.taskId === first.json.taskId).owner, null);

  // Re-claim by another device, then the earlier device completes from its stale snapshot.
  // Neither result is discarded: the first completion stays primary and the other is kept.
  const staleSnapshot = returned.json.room.tasks.find((task) => task.taskId === first.json.taskId);
  await call(base, 'POST', roomPath + '/ops', op(tablet, { type: 'claim', taskId: first.json.taskId }));
  const complete = await call(base, 'POST', roomPath + '/ops', op(tablet, { type: 'complete', taskId: first.json.taskId, result: '素材已整理' }));
  assert.equal(complete.json.room.tasks.find((task) => task.taskId === first.json.taskId).result, '素材已整理');
  const late = await call(base, 'POST', roomPath + '/ops', op(phone, { type: 'complete', taskId: first.json.taskId, result: '另一份结果', baseRevision: staleSnapshot.revision }));
  assert.equal(late.status, 200);
  const taskAfterLate = late.json.room.tasks.find((task) => task.taskId === first.json.taskId);
  assert.equal(taskAfterLate.result, '素材已整理');
  assert.equal(taskAfterLate.alternateResults.length, 1);
  assert.equal(taskAfterLate.alternateResults[0].result, '另一份结果');
  assert.equal(taskAfterLate.conflict, true);
  const denied = await call(base, 'POST', roomPath + '/ops', op(outsider, { type: 'complete', taskId: first.json.taskId, result: '未参与' }));
  assert.equal(denied.status, 409);
  assert.equal(denied.json.code, 'COLLAB_NOT_OWNER');

  const claimSecond = await call(base, 'POST', roomPath + '/ops', op(phone, { type: 'claim', taskId: second.json.taskId }));
  assert.equal(claimSecond.status, 200);

  // Same opId retry is deduplicated and does not bump the revision.
  const opId = crypto.randomUUID();
  const replayBody = phone.envelope({ protocol: 1, opId, issuedAt: Date.now(), type: 'progress', taskId: second.json.taskId, progress: '一次' });
  const once = await call(base, 'POST', roomPath + '/ops', replayBody);
  const twice = await call(base, 'POST', roomPath + '/ops', replayBody);
  assert.equal(once.json.revision, twice.json.revision);
  assert.equal(twice.json.duplicate, true);
});

test('collaboration room pause, revision sync, dedupe and persistence survive restart', async (t) => {
  const phone = device();
  const { base, restart } = await harness(t, { botLiveDeviceKeys: [phone.fingerprint] });
  const created = await call(base, 'POST', '/collaboration/rooms', op(phone, { type: 'create_room', title: '跨设备复盘' }));
  const roomId = created.json.room.roomId;
  const roomPath = '/collaboration/rooms/' + roomId;
  const task = await call(base, 'POST', roomPath + '/ops', op(phone, { type: 'create_task', title: '整理结论' }));
  const taskId = task.json.taskId;

  const createOpId = crypto.randomUUID();
  const duplicateCreate = phone.envelope({ protocol: 1, opId: createOpId, issuedAt: Date.now(), type: 'create_task', title: '并行创建' });
  const once = await call(base, 'POST', roomPath + '/ops', duplicateCreate);
  const twice = await call(base, 'POST', roomPath + '/ops', duplicateCreate);
  assert.equal(twice.json.duplicate, true);
  assert.equal(once.json.room.tasks.length, twice.json.room.tasks.length);

  const paused = await call(base, 'POST', roomPath + '/ops', op(phone, { type: 'pause' }));
  assert.equal(paused.json.room.paused, true);
  const rejected = await call(base, 'POST', roomPath + '/ops', op(phone, { type: 'claim', taskId }));
  assert.equal(rejected.json.code, 'COLLAB_PAUSED');
  const resumed = await call(base, 'POST', roomPath + '/ops', op(phone, { type: 'resume' }));
  assert.equal(resumed.json.room.paused, false);
  const claimed = await call(base, 'POST', roomPath + '/ops', op(phone, { type: 'claim', taskId }));
  const revision = claimed.json.revision;

  const unchanged = await call(base, 'GET', roomPath + '?after=' + revision);
  assert.equal(unchanged.json.changes.length, 0);
  assert.equal(unchanged.json.reset, false);

  const { base: again } = await restart();
  const restored = await call(again, 'GET', roomPath);
  assert.equal(restored.status, 200);
  assert.equal(restored.json.room.tasks.length, 2);
  assert.equal(restored.json.room.tasks.find((item) => item.taskId === taskId).owner, phone.fingerprint);

  const afterRestart = await call(again, 'POST', roomPath + '/ops', op(phone, { type: 'progress', taskId, progress: '重启后继续' }));
  assert.equal(afterRestart.status, 200);
  assert.equal(afterRestart.json.revision, revision + 1);

  const replayAfterRestart = await call(again, 'POST', roomPath + '/ops', duplicateCreate);
  assert.equal(replayAfterRestart.json.duplicate, true);
  assert.equal(replayAfterRestart.json.room.tasks.length, 2);

  const list = await call(again, 'GET', '/collaboration/rooms');
  assert.equal(list.json.rooms.length, 1);
  assert.equal(list.json.rooms[0].roomId, roomId);
  assert.equal(list.json.rooms[0].taskCount, 2);
});
