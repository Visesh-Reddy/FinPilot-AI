import assert from 'node:assert/strict';
import { spawn, spawnSync } from 'node:child_process';
import { once } from 'node:events';
import { mkdtemp, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createServer } from 'node:http';
import { setTimeout } from 'node:timers/promises';

const scratch = await mkdtemp(join(tmpdir(), 'finpilot-'));
const classes = join(scratch, 'classes');
const compile = spawnSync('javac', ['-encoding', 'UTF-8', '-d', classes,
  'src/JsonString.java', 'src/FinPilot.java'], { stdio: 'inherit' });
let java;
let port;
let ollama;
let modelRequest;

async function stop() {
  if (!java || java.exitCode !== null || java.signalCode !== null) return;
  const exited = once(java, 'exit');
  java.kill();
  await exited;
}

async function start(ollamaUrl = '') {
  java = spawn('java', ['-cp', classes, 'FinPilot'], {
    env: { ...process.env, PORT: '0', FINPILOT_HOST: '127.0.0.1',
      FINPILOT_DATA: join(scratch, 'data'), FINPILOT_DEMO: 'false', OLLAMA_URL: ollamaUrl },
    stdio: ['ignore', 'pipe', 'inherit']
  });
  let output = '';
  port = undefined;
  java.stdout.on('data', (chunk) => {
    output += chunk;
    const match = output.match(/localhost:(\d+)/);
    if (match) port = Number(match[1]);
  });
  for (let attempt = 0; !port && java.exitCode === null && attempt < 100; attempt++) await setTimeout(100);
  assert.ok(port, 'Java server started');
}

async function request(path, expected, method = 'GET', data) {
  const response = await fetch('http://127.0.0.1:' + port + path, {
    method, headers: data ? { 'Content-Type': 'application/x-www-form-urlencoded' } : undefined,
    body: data ? new URLSearchParams(data) : undefined
  });
  assert.equal(response.status, expected, path);
  return response.headers.get('content-type').includes('application/json')
    ? response.json() : response.text();
}

try {
  assert.equal(compile.status, 0, 'Java compilation');
  await start();
  assert.match(await request('/', 200), /Financial dashboard/);
  assert.match(await request('/app.js', 200), /initialize/);
  assert.match(await request('/styles.css', 200), /metrics/);
  assert.equal((await request('/api/health', 200)).status, 'ok');
  assert.deepEqual((await request('/api/ledger', 200)).entries, []);
  const transaction = { category: 'Food', date: '2026-06-01', note: 'Food "and" groceries', amount: '125.25' };
  await request('/api/transactions', 400, 'POST', { ...transaction, amount: '-20' });
  await request('/api/transactions', 400, 'POST', { ...transaction, date: '2026-02-30' });
  const created = await request('/api/transactions', 201, 'POST', transaction);
  await request('/api/transactions', 200, 'POST', { ...transaction, id: created.id, amount: '135.25' });
  await request('/api/budgets', 200, 'POST', { month: '2026-06', amount: '100' });
  const fallback = await request('/api/insights?month=2026-06', 200);
  assert.equal(fallback.source, 'Rule-based');
  assert.match(fallback.summary, /35.25 over budget/);
  await stop();

  ollama = createServer(async (incoming, outgoing) => {
    let body = '';
    for await (const chunk of incoming) body += chunk;
    modelRequest = { path: incoming.url, ...JSON.parse(body) };
    outgoing.setHeader('Content-Type', 'application/json');
    outgoing.end(JSON.stringify({ response: 'Food was your largest expense.\nSpending exceeded your budget.' }));
  });
  ollama.listen(0, '127.0.0.1');
  await once(ollama, 'listening');
  await start('http://127.0.0.1:' + ollama.address().port);
  const restored = await request('/api/ledger', 200);
  assert.equal(restored.entries[0].note, transaction.note);
  assert.equal(restored.entries[0].amount, 135.25);
  assert.equal(restored.budgets['2026-06'], 100);
  const insight = await request('/api/insights?month=2026-06', 200);
  assert.equal(insight.source, 'Ollama');
  assert.match(insight.summary, /\nSpending/);
  assert.equal(modelRequest.path, '/api/generate');
  assert.match(modelRequest.prompt, /Food=135.25/);
  assert.ok(!modelRequest.prompt.includes(transaction.note));
  await request('/api/transactions', 200, 'DELETE', { id: created.id });
  await request('/api/transactions', 404, 'DELETE', { id: created.id });
  assert.deepEqual((await request('/api/ledger', 200)).entries, []);
  console.log('FinPilot smoke test passed.');
} finally {
  await stop();
  if (ollama) ollama.close();
  await rm(scratch, { force: true, recursive: true });
}

