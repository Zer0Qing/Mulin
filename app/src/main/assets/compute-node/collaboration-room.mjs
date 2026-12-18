/**
 * Multi-device collaboration task board store for muse-node.
 *
 * The paired node is the single source of truth for every room: devices submit
 * explicit task operations, the store validates authorship, dependency and
 * pause rules, and persists one JSON document per room. State stays small so
 * reconnecting devices can resume from their last seen revision.
 *
 * Only the room's own fields are stored. Chat messages, workspace files and
 * material packages never enter a room through this module.
 */

import crypto from 'node:crypto';
import fsp from 'node:fs/promises';
import path from 'node:path';

export const COLLABORATION_ROOM_PROTOCOL = 1;
export const COLLABORATION_ROOM_ID = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/;

const OP_ID = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/;
const MAX_ROOMS = 64;
const MAX_TASKS = 200;
const MAX_OPS = 300;
const MAX_SEEN_OPS = 1024;
const MAX_DEPENDS_ON = 20;
const MAX_TITLE = 160;
const MAX_NOTE = 4000;
const MAX_RESULT = 8000;
const MAX_DEVICE_NAME = 40;
const TASK_STATUSES = new Set(['open', 'claimed', 'in_progress', 'waiting_user', 'done']);
const OP_TYPES = new Set([
  'join', 'create_task', 'claim', 'progress', 'wait_user', 'return', 'complete', 'pause', 'resume',
]);
const CONTROL_CHARS = /[\u0000-\u0008\u000B\u000C\u000E-\u001F]/;

function roomError(status, code, message) {
  const error = new Error(message);
  error.status = status;
  error.code = code;
  return error;
}

function boundedText(value, field, max, { required = false } = {}) {
  if (value === undefined || value === null) {
    if (required) throw roomError(400, 'COLLAB_INVALID', `${field} 不能为空`);
    return '';
  }
  if (typeof value !== 'string') throw roomError(400, 'COLLAB_INVALID', `${field} 必须是文本`);
  const text = value.trim();
  if (required && text.length === 0) throw roomError(400, 'COLLAB_INVALID', `${field} 不能为空`);
  if (text.length > max) throw roomError(400, 'COLLAB_INVALID', `${field} 超过长度限制`);
  if (CONTROL_CHARS.test(text)) throw roomError(400, 'COLLAB_INVALID', `${field} 含有非法字符`);
  return text;
}

function validOpId(value) {
  if (typeof value !== 'string' || !OP_ID.test(value)) {
    throw roomError(400, 'COLLAB_INVALID', '操作编号不合法');
  }
  return value;
}

function validTaskId(value) {
  if (typeof value !== 'string' || !OP_ID.test(value)) {
    throw roomError(400, 'COLLAB_INVALID', '任务编号不合法');
  }
  return value;
}

function clone(value) {
  return JSON.parse(JSON.stringify(value));
}

function emptyRoom(id, actor, title, deviceName, now) {
  return {
    schema: 1,
    roomId: id,
    title,
    createdAt: now,
    createdBy: actor,
    revision: 0,
    paused: false,
    pausedBy: null,
    pausedAt: null,
    members: {},
    tasks: [],
    ops: [],
    seenOps: {},
  };
}

/** Deterministic winner: completed results win, earliest then stable id. */
function pickResult(results) {
  if (!results.length) return null;
  return [...results].sort((left, right) =>
    (left.at - right.at) || left.resultId.localeCompare(right.resultId) || left.by.localeCompare(right.by))[0];
}

function taskView(task) {
  const winner = pickResult(task.results || []);
  const alternates = (task.results || []).filter((entry) => winner && entry.resultId !== winner.resultId);
  const status = winner ? 'done' : task.status;
  return {
    taskId: task.taskId,
    title: task.title,
    note: task.note || '',
    status: TASK_STATUSES.has(status) ? status : 'open',
    owner: task.owner || null,
    ownerName: task.ownerName || '',
    progress: task.progress || '',
    waitReason: task.waitReason || null,
    dependsOn: [...(task.dependsOn || [])],
    result: winner ? winner.result : null,
    resultBy: winner ? winner.by : null,
    resultAt: winner ? winner.at : null,
    alternateResults: alternates.map((entry) => ({
      resultId: entry.resultId,
      by: entry.by,
      result: entry.result,
      at: entry.at,
    })),
    conflict: alternates.length > 0 || Boolean(task.conflict),
    createdBy: task.createdBy,
    createdAt: task.createdAt,
    updatedAt: task.updatedAt,
    revision: task.revision,
  };
}

function roomView(room) {
  const tasks = room.tasks.map(taskView);
  return {
    protocol: COLLABORATION_ROOM_PROTOCOL,
    roomId: room.roomId,
    title: room.title,
    createdAt: room.createdAt,
    createdBy: room.createdBy,
    revision: room.revision,
    paused: room.paused === true,
    pausedBy: room.pausedBy || null,
    members: Object.values(room.members || {}).map((member) => ({
      fingerprint: member.fingerprint,
      name: member.name || '',
      joinedAt: member.joinedAt,
      lastSeenAt: member.lastSeenAt || member.joinedAt,
    })),
    tasks,
    openCount: tasks.filter((task) => task.status !== 'done').length,
    doneCount: tasks.filter((task) => task.status === 'done').length,
  };
}

function summarize(room) {
  const view = roomView(room);
  return {
    roomId: room.roomId,
    title: room.title,
    revision: view.revision,
    paused: view.paused,
    taskCount: view.tasks.length,
    openCount: view.openCount,
    doneCount: view.doneCount,
    memberCount: view.members.length,
    createdAt: room.createdAt,
    updatedAt: room.updatedAt || room.createdAt,
  };
}

export class CollaborationRoomStore {
  constructor({ directory, logger = null, now = () => Date.now(), maxRooms = MAX_ROOMS } = {}) {
    this.directory = directory;
    this.logger = logger;
    this.now = now;
    this.maxRooms = maxRooms;
    this.rooms = new Map();
    this.createRecords = null;
    this.lock = Promise.resolve();
  }

  async init() {
    await fsp.mkdir(this.directory, { recursive: true, mode: 0o700 });
  }

  serialize(task) {
    const run = this.lock.then(task, task);
    this.lock = run.then(() => {}, () => {});
    return run;
  }

  roomFile(roomId) {
    return path.join(this.directory, `room-${roomId}.json`);
  }

  async loadRoom(roomId) {
    if (!COLLABORATION_ROOM_ID.test(roomId || '')) throw roomError(404, 'COLLAB_NOT_FOUND', '协作房间不存在');
    if (this.rooms.has(roomId)) return this.rooms.get(roomId);
    let raw;
    try {
      raw = await fsp.readFile(this.roomFile(roomId), 'utf8');
    } catch (error) {
      if (error.code === 'ENOENT') return null;
      throw error;
    }
    const room = JSON.parse(raw);
    if (!room || room.schema !== 1 || room.roomId !== roomId || !Array.isArray(room.tasks)) {
      throw roomError(409, 'COLLAB_STORAGE', '协作房间记录损坏');
    }
    this.rooms.set(roomId, room);
    return room;
  }

  async saveRoom(room) {
    await fsp.mkdir(this.directory, { recursive: true, mode: 0o700 });
    room.updatedAt = this.now();
    const file = this.roomFile(room.roomId);
    const temp = `${file}.${crypto.randomBytes(6).toString('hex')}.tmp`;
    await fsp.writeFile(temp, JSON.stringify(room), { mode: 0o600 });
    await fsp.rename(temp, file);
  }

  touchMember(room, actor, deviceName, now) {
    const existing = room.members[actor];
    const name = boundedText(deviceName, 'deviceName', MAX_DEVICE_NAME);
    if (!existing) {
      room.members[actor] = { fingerprint: actor, name, joinedAt: now, lastSeenAt: now };
      return true;
    }
    existing.lastSeenAt = now;
    if (name && name !== existing.name) existing.name = name;
    return false;
  }

  recordOp(room, opId, type, actor, now, extra = {}) {
    room.revision += 1;
    const entry = { seq: room.revision, at: now, actor, type, ...extra };
    room.ops.push(entry);
    if (room.ops.length > MAX_OPS) room.ops.splice(0, room.ops.length - MAX_OPS);
    if (opId) {
      room.seenOps[opId] = room.revision;
      const seen = Object.keys(room.seenOps);
      if (seen.length > MAX_SEEN_OPS) {
        for (const key of seen.slice(0, seen.length - MAX_SEEN_OPS)) delete room.seenOps[key];
      }
    }
    return entry;
  }

  changesSince(room, after) {
    const changes = room.ops.filter((entry) => entry.seq > after).map((entry) => clone(entry));
    const floor = room.ops.length > 0 ? room.ops[0].seq - 1 : room.revision;
    return { changes, reset: after > room.revision || after < floor };
  }

  async roomFiles() {
    try {
      return (await fsp.readdir(this.directory)).filter((name) => /^room-[a-f0-9-]{36}\.json$/.test(name)).sort();
    } catch (error) {
      if (error.code === 'ENOENT') return [];
      throw error;
    }
  }

  async listRooms() {
    return this.serialize(async () => {
      const rooms = [];
      for (const name of await this.roomFiles()) {
        const roomId = name.slice('room-'.length, -'.json'.length);
        try {
          const room = await this.loadRoom(roomId);
          if (room) rooms.push(summarize(room));
        } catch (error) {
          this.logger?.warn?.(`collaboration room skipped: ${error.code || error.message}`);
        }
      }
      rooms.sort((left, right) => (right.updatedAt - left.updatedAt) || left.roomId.localeCompare(right.roomId));
      return { rooms };
    });
  }

  async getRoom(roomId, after = 0) {
    const cursor = Number.isSafeInteger(after) && after >= 0 ? after : 0;
    return this.serialize(async () => {
      const room = await this.loadRoom(roomId);
      if (!room) throw roomError(404, 'COLLAB_NOT_FOUND', '协作房间不存在');
      const { changes, reset } = this.changesSince(room, cursor);
      return { room: roomView(room), revision: room.revision, reset, changes };
    });
  }

  async createOps() {
    if (this.createRecords) return this.createRecords;
    let records = {};
    try {
      const parsed = JSON.parse(await fsp.readFile(this.createOpsFile(), 'utf8'));
      if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) records = parsed;
    } catch (error) {
      if (error.code !== 'ENOENT' && !(error instanceof SyntaxError)) throw error;
    }
    this.createRecords = records;
    return records;
  }

  createOpsFile() {
    return path.join(this.directory, 'create-ops.json');
  }

  async saveCreateOps(records) {
    await fsp.mkdir(this.directory, { recursive: true, mode: 0o700 });
    const file = this.createOpsFile();
    const temp = `${file}.${crypto.randomBytes(6).toString('hex')}.tmp`;
    await fsp.writeFile(temp, JSON.stringify(records), { mode: 0o600 });
    await fsp.rename(temp, file);
  }

  async createRoom(actor, request) {
    const title = boundedText(request?.title, 'title', MAX_TITLE, { required: true });
    const opId = validOpId(request?.opId);
    return this.serialize(async () => {
      const records = await this.createOps();
      const previousRoomId = records[opId];
      if (previousRoomId) {
        const previous = await this.loadRoom(previousRoomId).catch(() => null);
        if (previous) return { room: roomView(previous), revision: previous.revision, duplicate: true };
      }
      if ((await this.roomFiles()).length >= this.maxRooms) {
        throw roomError(409, 'COLLAB_LIMIT', '协作房间数量已达上限');
      }
      const now = this.now();
      const room = emptyRoom(crypto.randomUUID(), actor, title, request?.deviceName, now);
      this.touchMember(room, actor, request?.deviceName, now);
      this.recordOp(room, opId, 'create_room', actor, now);
      await this.saveRoom(room);
      this.rooms.set(room.roomId, room);
      records[opId] = room.roomId;
      const ids = Object.keys(records);
      if (ids.length > 512) for (const old of ids.slice(0, ids.length - 512)) delete records[old];
      await this.saveCreateOps(records);
      return { room: roomView(room), revision: room.revision };
    });
  }

  async applyOp(actor, roomId, request) {
    const opId = validOpId(request?.opId);
    const type = typeof request?.type === 'string' && OP_TYPES.has(request.type) ? request.type : null;
    if (!type) throw roomError(400, 'COLLAB_INVALID', '不支持的协作操作');
    return this.serialize(async () => {
      const room = await this.loadRoom(roomId);
      if (!room) throw roomError(404, 'COLLAB_NOT_FOUND', '协作房间不存在');
      const now = this.now();
      if (room.seenOps[opId]) {
        return {
          room: roomView(room),
          revision: room.revision,
          duplicate: true,
          changes: this.changesSince(room, room.revision).changes,
        };
      }
      if (type === 'resume') {
        return this.applyResume(room, actor, opId, request, now);
      }
      if (type === 'join') {
        return this.applyJoin(room, actor, opId, request, now);
      }
      if (type === 'pause') {
        return this.applyPause(room, actor, opId, request, now);
      }
      if (room.paused) throw roomError(409, 'COLLAB_PAUSED', '协作房间已暂停，只接受恢复操作');
      switch (type) {
        case 'create_task': return this.applyCreateTask(room, actor, opId, request, now);
        case 'claim': return this.applyClaim(room, actor, opId, request, now);
        case 'progress': return this.applyProgress(room, actor, opId, request, now);
        case 'wait_user': return this.applyWaitUser(room, actor, opId, request, now);
        case 'return': return this.applyReturn(room, actor, opId, request, now);
        case 'complete': return this.applyComplete(room, actor, opId, request, now);
        default: throw roomError(400, 'COLLAB_INVALID', '不支持的协作操作');
      }
    });
  }

  async applyJoin(room, actor, opId, request, now) {
    const added = this.touchMember(room, actor, request?.deviceName, now);
    if (added || boundedText(request?.deviceName, 'deviceName', MAX_DEVICE_NAME)) {
      this.recordOp(room, opId, 'join', actor, now);
      await this.saveRoom(room);
    }
    return { room: roomView(room), revision: room.revision, duplicate: !added, changes: [] };
  }

  async applyResume(room, actor, opId, request, now) {
    if (!room.paused) {
      this.touchMember(room, actor, request?.deviceName, now);
      return { room: roomView(room), revision: room.revision, duplicate: true, changes: [] };
    }
    this.touchMember(room, actor, request?.deviceName, now);
    room.paused = false;
    room.pausedBy = null;
    room.pausedAt = null;
    this.recordOp(room, opId, 'resume', actor, now);
    await this.saveRoom(room);
    return { room: roomView(room), revision: room.revision, changes: [] };
  }

  async applyPause(room, actor, opId, request, now) {
    if (room.paused) return { room: roomView(room), revision: room.revision, duplicate: true, changes: [] };
    this.touchMember(room, actor, request?.deviceName, now);
    room.paused = true;
    room.pausedBy = actor;
    room.pausedAt = now;
    this.recordOp(room, opId, 'pause', actor, now);
    await this.saveRoom(room);
    return { room: roomView(room), revision: room.revision, changes: [] };
  }

  requireBase(task, request, { allowStale = false } = {}) {
    if (allowStale) return;
    const base = request?.baseRevision;
    if (base !== undefined && base !== null && base !== task.revision) {
      throw roomError(409, 'COLLAB_STALE', '任务已被其他成员更新，请刷新后再试');
    }
  }

  findTask(room, request) {
    const taskId = validTaskId(request?.taskId);
    const task = room.tasks.find((entry) => entry.taskId === taskId);
    if (!task) throw roomError(404, 'COLLAB_TASK_NOT_FOUND', '协作任务不存在');
    return task;
  }

  pendingDependencies(room, task) {
    const byId = new Map(room.tasks.map((entry) => [entry.taskId, entry]));
    return (task.dependsOn || []).filter((id) => {
      const dependency = byId.get(id);
      if (!dependency) return true;
      return !(dependency.status === 'done' || pickResult(dependency.results || []));
    });
  }

  ensureDependenciesDone(room, task) {
    const pending = this.pendingDependencies(room, task);
    if (pending.length > 0) {
      throw roomError(409, 'COLLAB_DEPENDENCY', `还有前置任务未完成：${pending.join(', ')}`);
    }
  }

  async applyCreateTask(room, actor, opId, request, now) {
    if (room.tasks.length >= MAX_TASKS) throw roomError(409, 'COLLAB_LIMIT', '协作任务数量已达上限');
    const existing = request?.taskId
      ? room.tasks.find((entry) => entry.taskId === request.taskId)
      : null;
    if (existing) {
      return { room: roomView(room), revision: room.revision, duplicate: true, changes: [], taskId: existing.taskId };
    }
    const taskId = request?.taskId ? validTaskId(request.taskId) : crypto.randomUUID();
    const title = boundedText(request?.title, 'title', MAX_TITLE, { required: true });
    const note = boundedText(request?.note, 'note', MAX_NOTE);
    const rawDeps = request?.dependsOn === undefined ? [] : request.dependsOn;
    if (!Array.isArray(rawDeps)) throw roomError(400, 'COLLAB_INVALID', 'dependsOn 必须是任务编号列表');
    const dependsOn = [];
    for (const value of rawDeps) {
      const id = validTaskId(value);
      if (id === taskId) throw roomError(400, 'COLLAB_INVALID', '任务不能依赖自己');
      if (!room.tasks.some((entry) => entry.taskId === id)) {
        throw roomError(400, 'COLLAB_UNKNOWN_TASK', '依赖的任务不存在');
      }
      if (!dependsOn.includes(id)) dependsOn.push(id);
      if (dependsOn.length > MAX_DEPENDS_ON) throw roomError(400, 'COLLAB_INVALID', '依赖任务数量超过上限');
    }
    this.touchMember(room, actor, request?.deviceName, now);
    const task = {
      taskId,
      title,
      note,
      status: 'open',
      owner: null,
      ownerName: '',
      progress: '',
      waitReason: null,
      dependsOn,
      claimants: [],
      results: [],
      createdBy: actor,
      createdAt: now,
      updatedAt: now,
      revision: 1,
    };
    room.tasks.push(task);
    this.recordOp(room, opId, 'create_task', actor, now, { taskId });
    await this.saveRoom(room);
    return { room: roomView(room), revision: room.revision, taskId, changes: [] };
  }

  async applyClaim(room, actor, opId, request, now) {
    const task = this.findTask(room, request);
    if (task.status === 'done' || pickResult(task.results || [])) {
      throw roomError(409, 'COLLAB_TASK_DONE', '任务已完成');
    }
    if (task.owner) {
      if (task.owner === actor) {
        return { room: roomView(room), revision: room.revision, duplicate: true, changes: [], taskId: task.taskId };
      }
      if (task.status === 'waiting_user') {
        throw roomError(409, 'COLLAB_WAITING_USER', '任务正在等待用户处理，暂不能领取');
      }
      throw roomError(409, 'COLLAB_TASK_CLAIMED', '任务已被其他成员领取');
    }
    this.requireBase(task, request);
    this.ensureDependenciesDone(room, task);
    this.touchMember(room, actor, request?.deviceName, now);
    const previousOwner = null;
    task.owner = actor;
    task.ownerName = room.members[actor]?.name || '';
    task.status = 'claimed';
    if (!Array.isArray(task.claimants)) task.claimants = [];
    if (!task.claimants.includes(actor)) task.claimants.push(actor);
    task.waitReason = null;
    task.progress = task.progress || '';
    task.updatedAt = now;
    task.revision += 1;
    this.recordOp(room, opId, 'claim', actor, now, { taskId: task.taskId });
    await this.saveRoom(room);
    return { room: roomView(room), revision: room.revision, taskId: task.taskId, previousOwner, changes: [] };
  }

  requireOwner(task, actor) {
    if (!task.owner || task.owner !== actor) throw roomError(409, 'COLLAB_NOT_OWNER', '只有当前负责人可以执行该操作');
  }

  requireOwnerOrClaimant(task, actor) {
    if (task.owner === actor) return;
    if (Array.isArray(task.claimants) && task.claimants.includes(actor)) return;
    throw roomError(409, 'COLLAB_NOT_OWNER', '只有参与过这个任务的设备可以提交结果');
  }

  async applyProgress(room, actor, opId, request, now) {
    const task = this.findTask(room, request);
    if (task.status === 'done' || pickResult(task.results || [])) throw roomError(409, 'COLLAB_TASK_DONE', '任务已完成');
    this.requireOwner(task, actor);
    this.requireBase(task, request);
    const progress = boundedText(request?.progress, 'progress', MAX_NOTE, { required: true });
    this.touchMember(room, actor, request?.deviceName, now);
    task.progress = progress;
    task.status = 'in_progress';
    task.updatedAt = now;
    task.revision += 1;
    this.recordOp(room, opId, 'progress', actor, now, { taskId: task.taskId });
    await this.saveRoom(room);
    return { room: roomView(room), revision: room.revision, taskId: task.taskId, changes: [] };
  }

  async applyWaitUser(room, actor, opId, request, now) {
    const task = this.findTask(room, request);
    if (task.status === 'done' || pickResult(task.results || [])) throw roomError(409, 'COLLAB_TASK_DONE', '任务已完成');
    this.requireOwner(task, actor);
    this.requireBase(task, request);
    const reason = boundedText(request?.reason, 'reason', MAX_TITLE, { required: true });
    this.touchMember(room, actor, request?.deviceName, now);
    task.waitReason = reason;
    task.status = 'waiting_user';
    task.updatedAt = now;
    task.revision += 1;
    this.recordOp(room, opId, 'wait_user', actor, now, { taskId: task.taskId });
    await this.saveRoom(room);
    return { room: roomView(room), revision: room.revision, taskId: task.taskId, changes: [] };
  }

  async applyReturn(room, actor, opId, request, now) {
    const task = this.findTask(room, request);
    if (task.status === 'done' || pickResult(task.results || [])) throw roomError(409, 'COLLAB_TASK_DONE', '任务已完成');
    this.requireOwner(task, actor);
    this.requireBase(task, request);
    this.touchMember(room, actor, request?.deviceName, now);
    const previousOwner = task.owner;
    task.owner = null;
    task.ownerName = '';
    task.status = 'open';
    task.waitReason = null;
    task.updatedAt = now;
    task.revision += 1;
    this.recordOp(room, opId, 'return', actor, now, { taskId: task.taskId });
    await this.saveRoom(room);
    return { room: roomView(room), revision: room.revision, taskId: task.taskId, previousOwner, changes: [] };
  }

  async applyComplete(room, actor, opId, request, now) {
    const task = this.findTask(room, request);
    // A device that claimed the task earlier may finish from a stale snapshot; its result is kept beside the winner.
    this.requireOwnerOrClaimant(task, actor);
    this.ensureDependenciesDone(room, task);
    const result = boundedText(request?.result, 'result', MAX_RESULT, { required: true });
    const results = task.results || (task.results = []);
    const repeated = results.find((entry) => entry.by === actor && entry.result === result);
    if (repeated) {
      return { room: roomView(room), revision: room.revision, duplicate: true, changes: [], taskId: task.taskId };
    }
    this.touchMember(room, actor, request?.deviceName, now);
    const conflict = results.length > 0;
    results.push({
      resultId: crypto.randomUUID(),
      by: actor,
      result,
      at: now,
    });
    task.status = 'done';
    task.conflict = conflict || task.conflict === true;
    task.waitReason = null;
    task.updatedAt = now;
    task.revision += 1;
    this.recordOp(room, opId, 'complete', actor, now, { taskId: task.taskId, conflict });
    await this.saveRoom(room);
    return {
      room: roomView(room),
      revision: room.revision,
      taskId: task.taskId,
      conflict,
      changes: [],
    };
  }
}
