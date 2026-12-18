import readline from 'node:readline';

const input = readline.createInterface({ input: process.stdin });
const sessionId = 'fixture-acp-session';
const send = (message) => process.stdout.write(JSON.stringify({ jsonrpc: '2.0', ...message }) + '\n');
const reply = (id, result) => send({ id, result });
let pending;
let turnCount = 0;
for await (const line of input) {
  const request = JSON.parse(line);
  const { id, method, params } = request;
  switch (method) {
    case 'initialize':
      reply(id, { protocolVersion: process.argv.includes('--unsupported') ? 2 : 1, agentInfo: { name: 'fixture', version: '1' } });
      break;
    case 'session/new':
      if (!params.cwd || params.mcpServers.length !== 0) throw Error('Unexpected session configuration');
      reply(id, { sessionId });
      break;
    case 'session/prompt': {
      if (params.sessionId !== sessionId) throw Error('Session scope changed');
      turnCount += 1;
      const text = params.prompt[0].text;
      if (text === 'wait for cancel') {
        pending = id;
      } else if (text === 'check permissions') {
        pending = id;
        send({ id: 'permission', method: 'session/request_permission', params: { sessionId, options: [] } });
      } else {
        send({ method: 'session/update', params: { sessionId: 'wrong-session', update: {
          sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: 'unrelated' },
        } } });
        send({ method: 'session/update', params: { sessionId, update: {
          sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: 'turn ' + turnCount + ': ' + text },
        } } });
        reply(id, { stopReason: 'end_turn' });
      }
      break;
    }
    case 'session/cancel':
      if (pending !== undefined) reply(pending, { stopReason: 'cancelled' });
      pending = undefined;
      break;
    default:
      if (id === 'permission' && request.result?.outcome?.outcome === 'cancelled' && pending !== undefined) {
        reply(pending, { stopReason: 'end_turn' });
        pending = undefined;
      }
  }
}
