import { createServer } from 'node:http';
import { randomBytes, timingSafeEqual } from 'node:crypto';
import { chmodSync, existsSync, mkdirSync, unlinkSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { atomicWriteJson } from './atomic-fs.mjs';

const DEFAULT_MAX_BODY_BYTES = 16 * 1024 * 1024; // 16 MB for pasted-text / office preview payloads
export const ANDROID_BRIDGE_FILE = 'android-bridge.json';

function safeBearerMatch(authHeader, expectedToken) {
  if (typeof authHeader !== 'string' || !expectedToken) return false;
  const prefix = 'Bearer ';
  if (!authHeader.startsWith(prefix)) return false;
  const actual = Buffer.from(authHeader.slice(prefix.length).trim(), 'utf8');
  const expected = Buffer.from(expectedToken, 'utf8');
  if (actual.length !== expected.length) return false;
  return timingSafeEqual(actual, expected);
}

function readJsonBody(req, maxBytes = DEFAULT_MAX_BODY_BYTES) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let total = 0;
    req.on('data', chunk => {
      total += chunk.length;
      if (total > maxBytes) {
        reject(new Error('Request payload too large'));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on('end', () => {
      const raw = Buffer.concat(chunks).toString('utf8').trim();
      if (!raw) {
        resolve({});
        return;
      }
      try {
        resolve(JSON.parse(raw));
      } catch {
        reject(new Error('Invalid JSON payload'));
      }
    });
    req.on('error', reject);
  });
}

function writeJson(res, status, payload) {
  const body = Buffer.from(JSON.stringify(payload), 'utf8');
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': body.length,
    'Cache-Control': 'no-store',
    'X-Content-Type-Options': 'nosniff'
  });
  res.end(body);
}

function safeRemove(path) {
  try {
    if (existsSync(path)) unlinkSync(path);
  } catch {}
}

/**
 * Starts the loopback HTTP bridge that connects Android WebView (via
 * PowertoolsBridgeProxy / AndroidBridge.powertoolsRpc) directly to
 * Powertools' native-host RPC dispatcher without Electron CDP.
 */
export async function startAndroidWebViewBridge({
  dataDir,
  version = '',
  getNativeSource,
  dispatchRpc,
  onConnected,
  onEventPoll,
  host = '127.0.0.1',
  port = 0,
  token = randomBytes(32).toString('hex')
} = {}) {
  if (!dataDir) throw new Error('dataDir is required');
  if (typeof getNativeSource !== 'function') throw new Error('getNativeSource is required');
  if (typeof dispatchRpc !== 'function') throw new Error('dispatchRpc is required');

  const bridgeFile = join(dataDir, ANDROID_BRIDGE_FILE);
  mkdirSync(dirname(bridgeFile), { recursive: true });

  const server = createServer(async (req, res) => {
    try {
      const url = new URL(req.url || '/', `http://${host}`);
      const pathname = url.pathname;

      if (pathname === '/bridge/health' && req.method === 'GET') {
        if (!safeBearerMatch(req.headers.authorization, token)) {
          writeJson(res, 401, { ok: false, error: 'Unauthorized' });
          return;
        }
        writeJson(res, 200, {
          ok: true,
          version,
          mode: 'android-webview',
          pid: process.pid
        });
        return;
      }

      if (pathname === '/bridge/native-source.js' && req.method === 'GET') {
        if (!safeBearerMatch(req.headers.authorization, token)) {
          writeJson(res, 401, { ok: false, error: 'Unauthorized' });
          return;
        }
        const origin = url.searchParams.get('origin') || '';
        const ua = url.searchParams.get('ua') || '';
        const source = await getNativeSource({ origin, ua });
        try { onConnected?.({ origin, ua }); } catch {}
        const body = Buffer.from(String(source || ''), 'utf8');
        res.writeHead(200, {
          'Content-Type': 'application/javascript; charset=utf-8',
          'Content-Length': body.length,
          'Cache-Control': 'no-store',
          'X-Content-Type-Options': 'nosniff'
        });
        res.end(body);
        return;
      }

      if (pathname === '/bridge/rpc' && req.method === 'POST') {
        if (!safeBearerMatch(req.headers.authorization, token)) {
          writeJson(res, 401, { ok: false, error: 'Unauthorized' });
          return;
        }
        const request = await readJsonBody(req);
        if (!request || !Number.isInteger(request.id) || typeof request.method !== 'string') {
          writeJson(res, 400, { ok: false, error: 'Invalid RPC request' });
          return;
        }
        const reply = await dispatchRpc(request);
        writeJson(res, 200, { id: request.id, reply });
        return;
      }

      if (pathname === '/bridge/events' && req.method === 'GET') {
        if (!safeBearerMatch(req.headers.authorization, token)) {
          writeJson(res, 401, { ok: false, error: 'Unauthorized' });
          return;
        }
        const since = Number(url.searchParams.get('since') || '0') || 0;
        const events = typeof onEventPoll === 'function' ? await onEventPoll(since) : [];
        writeJson(res, 200, { ok: true, events: Array.isArray(events) ? events : [] });
        return;
      }

      writeJson(res, 404, { ok: false, error: 'Not found' });
    } catch (error) {
      if (!res.headersSent) {
        writeJson(res, 500, { ok: false, error: error?.message || String(error) });
      } else {
        try { res.end(); } catch {}
      }
    }
  });

  await new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(port, host, resolve);
  });

  const addr = server.address();
  const actualPort = addr && typeof addr === 'object' ? addr.port : port;
  const descriptor = {
    port: actualPort,
    token,
    pid: process.pid,
    version,
    mode: 'android-webview',
    startedAt: Date.now()
  };
  atomicWriteJson(bridgeFile, descriptor);
  try { chmodSync(bridgeFile, 0o600); } catch {}

  let closed = false;
  const close = async () => {
    if (closed) return;
    closed = true;
    safeRemove(bridgeFile);
    await new Promise(resolve => server.close(() => resolve()));
  };

  return {
    port: actualPort,
    token,
    bridgeFile,
    url: `http://${host}:${actualPort}`,
    close
  };
}
