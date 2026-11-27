import crypto from 'node:crypto';
import EventEmitter from 'node:events';
import http from 'node:http';
import {
  AUTH_TIMEOUT_MS,
  BINARY_CHUNK_SIZE,
  DEFAULT_HOST,
  DEFAULT_PORT,
  HEARTBEAT_INTERVAL_MS,
  HEARTBEAT_TIMEOUT_MS,
  MAX_WS_PAYLOAD_BYTES,
} from '../config.js';
import { AuthManager } from '../auth/hmac.js';
import {
  ERROR_CODES,
  ProtocolError,
  WS_MESSAGE_TYPES,
  decodeBinaryFrame,
  encodeBinaryFrame as encodeProtoBinaryFrame,
  validateCommandParams,
  validateWsMessage,
} from '../protocol/schema.js';
import {
  FrameParser,
  WsFrameError,
  encodeBinaryFrame as encodeWsBinaryFrame,
  encodeCloseFrame,
  encodePongFrame,
  encodePingFrame,
  encodeTextFrame,
} from './frames.js';

const WS_MAGIC_GUID = '258EAFA5-E914-47DA-95CA-C5AB0DC85B11';

export class PilotWsServer extends EventEmitter {
  constructor({
    host = DEFAULT_HOST,
    port = DEFAULT_PORT,
    authManager = new AuthManager(),
    authTimeoutMs = AUTH_TIMEOUT_MS,
    heartbeatIntervalMs = HEARTBEAT_INTERVAL_MS,
    heartbeatTimeoutMs = HEARTBEAT_TIMEOUT_MS,
    maxPayloadBytes = MAX_WS_PAYLOAD_BYTES,
    onActivity = null,
  } = {}) {
    super();
    this.host = host;
    this.port = port;
    this.authManager = authManager;
    this.authTimeoutMs = authTimeoutMs;
    this.heartbeatIntervalMs = heartbeatIntervalMs;
    this.heartbeatTimeoutMs = heartbeatTimeoutMs;
    this.maxPayloadBytes = maxPayloadBytes;
    this.onActivity = onActivity;

    this.httpServer = null;
    this.activeSession = null;
    this.sessions = new Set();
    this.pendingCommands = new Map();
    this.heartbeatTimer = null;
    this.lastDeviceStatus = null;
  }

  async start() {
    if (this.httpServer) return this.address();

    this.httpServer = http.createServer((req, res) => {
      let pathname;
      try {
        pathname = new URL(req.url || '/', 'http://localhost').pathname;
      } catch {
        res.writeHead(400, { 'content-type': 'application/json' });
        res.end(JSON.stringify({ ok: false, error: 'Invalid request URL.' }));
        return;
      }
      if (pathname === '/health') {
        const body = JSON.stringify({
          ok: true,
          service: 'droidpilot',
          connected: Boolean(this.activeSession?.authenticated),
        });
        res.writeHead(200, {
          'content-type': 'application/json',
          'content-length': Buffer.byteLength(body),
        });
        res.end(body);
        return;
      }
      res.writeHead(426, { 'content-type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'WebSocket upgrade required.' }));
    });

    this.httpServer.on('upgrade', (req, socket, head) => {
      this.#handleUpgrade(req, socket, head);
    });

    await new Promise((resolve, reject) => {
      const onErr = (err) => {
        this.httpServer.off('listening', onListen);
        reject(err);
      };
      const onListen = () => {
        this.httpServer.off('error', onErr);
        resolve();
      };
      this.httpServer.once('error', onErr);
      this.httpServer.once('listening', onListen);
      this.httpServer.listen(this.port, this.host);
    });

    if (this.heartbeatIntervalMs > 0) {
      this.heartbeatTimer = setInterval(() => this.#tickHeartbeat(), this.heartbeatIntervalMs);
      this.heartbeatTimer.unref?.();
    }

    return this.address();
  }

  address() {
    if (!this.httpServer) return null;
    return this.httpServer.address();
  }

  getConnectedDevice() {
    if (!this.activeSession || !this.activeSession.authenticated) return null;
    return {
      deviceId: this.activeSession.deviceId,
      deviceName: this.activeSession.deviceName,
      sdkInt: this.activeSession.sdkInt,
      appVersion: this.activeSession.appVersion || null,
      connectedAt: this.activeSession.connectedAt,
      lastPongAt: this.activeSession.lastPongAt,
      latencyMs: this.activeSession.latencyMs,
      status: this.lastDeviceStatus,
    };
  }

  async close() {
    if (this.heartbeatTimer) {
      clearInterval(this.heartbeatTimer);
      this.heartbeatTimer = null;
    }

    this.#failAllPending(ERROR_CODES.ERR_DEVICE_OFFLINE, 'Server shutting down.');

    for (const session of Array.from(this.sessions)) {
      this.#closeSession(session, 1001, 'Server shutting down', { immediateDestroy: true });
    }
    this.activeSession = null;

    if (this.httpServer) {
      const srv = this.httpServer;
      this.httpServer = null;
      await new Promise((resolve) => {
        const forceTimer = setTimeout(() => resolve(), 500);
        forceTimer.unref?.();
        srv.close(() => {
          clearTimeout(forceTimer);
          resolve();
        });
        srv.closeIdleConnections?.();
        srv.closeAllConnections?.();
      });
    }
  }

  /**
   * Sends a validated RPC command to the currently connected Android device.
   */
  async sendCommand(command, params = {}, options = {}) {
    validateCommandParams(command, params);

    const session = this.activeSession;
    if (!session || !session.authenticated || session.socket.destroyed) {
      return {
        ok: false,
        error: {
          code: ERROR_CODES.ERR_DEVICE_OFFLINE,
          message: 'No Android device is currently connected to the DroidPilot server.',
        },
      };
    }

    const id = crypto.randomUUID();
    const timeoutMs = Number.isInteger(options.timeoutMs) && options.timeoutMs > 0 ? options.timeoutMs : 15_000;
    const binaryPayload = options.binaryPayload ? Buffer.from(options.binaryPayload) : null;

    const resultPromise = new Promise((resolve) => {
      const timer = setTimeout(() => {
        this.pendingCommands.delete(id);
        resolve({
          ok: false,
          error: {
            code: ERROR_CODES.ERR_TIMEOUT,
            message: `Command "${command}" timed out after ${timeoutMs}ms.`,
          },
        });
      }, timeoutMs);
      timer.unref?.();

      this.pendingCommands.set(id, {
        id,
        command,
        resolve,
        timer,
        response: null,
        chunks: new Map(),
        binaryMeta: null,
      });
    });

    try {
      if (binaryPayload !== null) {
        const sha256 = crypto.createHash('sha256').update(binaryPayload).digest('hex');
        const totalChunks = Math.max(1, Math.ceil(binaryPayload.length / BINARY_CHUNK_SIZE));
        for (let i = 0; i < totalChunks; i++) {
          const start = i * BINARY_CHUNK_SIZE;
          const end = Math.min(binaryPayload.length, start + BINARY_CHUNK_SIZE);
          const slice = binaryPayload.subarray(start, end);
          const protoFrame = encodeProtoBinaryFrame(
            {
              id,
              kind: options.binaryKind || 'file_upload',
              mime: options.binaryMime || 'application/octet-stream',
              chunkIndex: i,
              totalChunks,
              sha256,
            },
            slice,
          );
          session.socket.write(encodeWsBinaryFrame(protoFrame));
        }
      }

      const requestMsg = {
        type: WS_MESSAGE_TYPES.CMD_REQUEST,
        id,
        command,
        params,
      };
      session.socket.write(encodeTextFrame(JSON.stringify(requestMsg)));
      this.onActivity?.();
    } catch (err) {
      const entry = this.pendingCommands.get(id);
      if (entry) {
        clearTimeout(entry.timer);
        this.pendingCommands.delete(id);
      }
      return {
        ok: false,
        error: {
          code: ERROR_CODES.ERR_DEVICE_OFFLINE,
          message: `Failed to write command to device socket: ${err.message}`,
        },
      };
    }

    return resultPromise;
  }

  #handleUpgrade(req, socket, head) {
    let url;
    try {
      url = new URL(req.url || '/', 'http://localhost');
    } catch {
      socket.end('HTTP/1.1 400 Bad Request\r\nConnection: close\r\n\r\n');
      return;
    }
    if (url.pathname !== '/' && url.pathname !== '/ws') {
      socket.end('HTTP/1.1 404 Not Found\r\nConnection: close\r\n\r\n');
      return;
    }

    const upgrade = String(req.headers.upgrade || '').toLowerCase();
    const connection = String(req.headers.connection || '').toLowerCase();
    const version = String(req.headers['sec-websocket-version'] || '');
    const key = req.headers['sec-websocket-key'];

    if (
      upgrade !== 'websocket' ||
      !connection.split(',').some((token) => token.trim() === 'upgrade') ||
      version !== '13' ||
      typeof key !== 'string' ||
      Buffer.from(key, 'base64').length !== 16
    ) {
      socket.end('HTTP/1.1 400 Bad Request\r\nConnection: close\r\n\r\n');
      return;
    }

    const accept = crypto.createHash('sha1').update(`${key}${WS_MAGIC_GUID}`).digest('base64');
    socket.write(
      [
        'HTTP/1.1 101 Switching Protocols',
        'Upgrade: websocket',
        'Connection: Upgrade',
        `Sec-WebSocket-Accept: ${accept}`,
        '',
        '',
      ].join('\r\n'),
    );
    socket.setNoDelay?.(true);

    const session = {
      socket,
      parser: new FrameParser({ requireMasked: true, maxPayloadBytes: this.maxPayloadBytes }),
      authenticated: false,
      challenge: this.authManager.createChallenge(),
      authTimer: null,
      deviceId: null,
      deviceName: null,
      sdkInt: null,
      appVersion: null,
      connectedAt: null,
      lastPongAt: Date.now(),
      pingSentAt: null,
      latencyMs: null,
      closed: false,
    };
    this.sessions.add(session);

    session.authTimer = setTimeout(() => {
      if (!session.authenticated && !session.closed) {
        this.#sendAuthErrorAndClose(session, ERROR_CODES.ERR_AUTH_FAILED, 'Authentication challenge timed out.', 4001);
      }
    }, this.authTimeoutMs);
    session.authTimer.unref?.();

    this.#writeSocket(session, encodeTextFrame(JSON.stringify(session.challenge)));

    socket.on('data', (chunk) => this.#onSocketData(session, chunk));
    socket.on('end', () => {
      if (!session.socket.destroyed) session.socket.end();
      this.#cleanupSession(session);
    });
    socket.on('error', () => this.#cleanupSession(session));
    socket.on('close', () => this.#cleanupSession(session));

    if (head && head.length > 0) {
      this.#onSocketData(session, head);
    }
  }

  #writeSocket(session, data) {
    if (session.closed || session.socket.destroyed || !session.socket.writable) return false;
    try {
      session.socket.write(data);
      return true;
    } catch {
      return false;
    }
  }

  #onSocketData(session, chunk) {
    if (session.closed) return;
    let frames;
    try {
      frames = session.parser.push(chunk);
    } catch (err) {
      const code = err instanceof WsFrameError ? err.closeCode : 1002;
      this.#closeSession(session, code, err.message);
      return;
    }

    for (const frame of frames) {
      if (session.closed) break;
      this.#handleWsFrame(session, frame);
    }
  }

  #handleWsFrame(session, frame) {
    this.onActivity?.();

    switch (frame.type) {
      case 'ping':
        this.#writeSocket(session, encodePongFrame(frame.data));
        return;
      case 'pong': {
        const now = Date.now();
        session.lastPongAt = now;
        if (frame.data?.length === 8) {
          const sentTs = Number(frame.data.readBigUInt64BE(0));
          if (Number.isFinite(sentTs) && sentTs <= now) {
            session.latencyMs = Math.max(0, now - sentTs);
            session.pingSentAt = null;
            return;
          }
        }
        if (session.pingSentAt !== null) {
          session.latencyMs = Math.max(0, now - session.pingSentAt);
          session.pingSentAt = null;
        }
        return;
      }
      case 'close': {
        const replyCode = frame.code === 1005 ? 1000 : (frame.code || 1000);
        this.#closeSession(session, replyCode, frame.reason || '');
        return;
      }
      case 'binary':
        if (!session.authenticated) {
          this.#sendAuthErrorAndClose(session, ERROR_CODES.ERR_AUTH_FAILED, 'Authenticate before sending binary data.', 4001);
          return;
        }
        this.#handleBinaryFrame(session, frame.data);
        return;
      case 'text':
        this.#handleTextMessage(session, frame.data);
        return;
    }
  }

  #handleTextMessage(session, rawText) {
    let msg;
    try {
      msg = validateWsMessage(JSON.parse(rawText));
    } catch (err) {
      if (!session.authenticated) {
        this.#sendAuthErrorAndClose(session, ERROR_CODES.ERR_AUTH_FAILED, err.message, 4001);
      } else {
        this.emit('protocol_error', err);
      }
      return;
    }

    if (!session.authenticated) {
      if (msg.type !== WS_MESSAGE_TYPES.AUTH_RESPONSE) {
        this.#sendAuthErrorAndClose(session, ERROR_CODES.ERR_AUTH_FAILED, 'Expected auth_response first.', 4001);
        return;
      }
      this.#handleAuthResponse(session, msg);
      return;
    }

    switch (msg.type) {
      case WS_MESSAGE_TYPES.PING:
        this.#writeSocket(session, encodeTextFrame(JSON.stringify({ type: WS_MESSAGE_TYPES.PONG, ts: Date.now() })));
        break;
      case WS_MESSAGE_TYPES.PONG:
        session.lastPongAt = Date.now();
        break;
      case WS_MESSAGE_TYPES.DEVICE_STATUS:
        this.lastDeviceStatus = msg;
        this.emit('device_status', msg);
        break;
      case WS_MESSAGE_TYPES.CMD_RESPONSE:
        this.#handleCmdResponse(msg);
        break;
      default:
        break;
    }
  }

  #handleAuthResponse(session, msg) {
    const result = this.authManager.verifyResponse(session.challenge, msg);
    if (!result.ok) {
      this.#sendAuthErrorAndClose(session, result.code, result.message, 4001);
      return;
    }

    if (this.activeSession && this.activeSession !== session && !this.activeSession.closed) {
      if (this.activeSession.deviceId !== msg.deviceId) {
        this.#sendAuthErrorAndClose(
          session,
          ERROR_CODES.ERR_DEVICE_BUSY,
          'Another device is already connected to this server.',
          4003,
        );
        return;
      }
      // Same device reconnected: replace stale socket cleanly
      this.#closeSession(this.activeSession, 1000, 'Replaced by reconnect');
    }

    if (session.authTimer) {
      clearTimeout(session.authTimer);
      session.authTimer = null;
    }

    session.authenticated = true;
    session.deviceId = msg.deviceId;
    session.deviceName = typeof msg.deviceName === 'string' ? msg.deviceName : 'Android Device';
    session.sdkInt = Number.isInteger(msg.sdkInt) ? msg.sdkInt : null;
    session.appVersion = typeof msg.appVersion === 'string' ? msg.appVersion : null;
    session.connectedAt = new Date().toISOString();
    session.lastPongAt = Date.now();
    this.activeSession = session;

    this.#writeSocket(
      session,
      encodeTextFrame(
        JSON.stringify({
          type: WS_MESSAGE_TYPES.AUTH_OK,
          sessionToken: result.sessionToken,
        }),
      ),
    );
    this.emit('device_connected', this.getConnectedDevice());
  }

  #handleBinaryFrame(session, data) {
    let decoded;
    try {
      decoded = decodeBinaryFrame(data);
    } catch (err) {
      this.emit('protocol_error', err);
      return;
    }

    const { metadata, payload } = decoded;
    const entry = this.pendingCommands.get(metadata.id);
    if (!entry) return;

    const chunkIndex = metadata.chunkIndex ?? 0;
    const totalChunks = metadata.totalChunks ?? 1;
    if (
      !Number.isInteger(chunkIndex) ||
      chunkIndex < 0 ||
      !Number.isInteger(totalChunks) ||
      totalChunks < 1 ||
      totalChunks > 100_000 ||
      chunkIndex >= totalChunks
    ) {
      this.emit(
        'protocol_error',
        new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `Invalid binary chunk indices: ${chunkIndex}/${totalChunks}`),
      );
      return;
    }

    entry.chunks.set(chunkIndex, payload);
    entry.binaryMeta = metadata;
    this.#tryCompletePending(metadata.id);
  }

  #handleCmdResponse(msg) {
    const entry = this.pendingCommands.get(msg.id);
    if (!entry) return;
    entry.response = msg;
    this.#tryCompletePending(msg.id);
  }

  #tryCompletePending(id) {
    const entry = this.pendingCommands.get(id);
    if (!entry || !entry.response) return;

    const res = entry.response;
    const expectsBinary = Boolean(res.ok && res.data?.hasBinary);
    const expectedChunks = expectsBinary ? (res.data?.totalChunks ?? entry.binaryMeta?.totalChunks ?? 1) : 0;

    if (expectsBinary && (!Number.isInteger(expectedChunks) || expectedChunks < 1 || expectedChunks > 100_000)) {
      clearTimeout(entry.timer);
      this.pendingCommands.delete(id);
      entry.resolve({
        ok: false,
        error: {
          code: ERROR_CODES.ERR_INVALID_PAYLOAD,
          message: `Invalid totalChunks (${expectedChunks}) for command ${entry.command}.`,
        },
      });
      return;
    }

    if (expectsBinary) {
      for (let i = 0; i < expectedChunks; i++) {
        if (!entry.chunks.has(i)) return;
      }
    }

    clearTimeout(entry.timer);
    this.pendingCommands.delete(id);

    if (!expectsBinary) {
      entry.resolve({
        ok: res.ok,
        data: res.data ?? null,
        error: res.error ?? null,
      });
      return;
    }

    const ordered = [];
    for (let i = 0; i < expectedChunks; i++) {
      ordered.push(entry.chunks.get(i));
    }

    const binary = ordered.length === 1 ? ordered[0] : Buffer.concat(ordered);
    const expectedSha = res.data?.sha256 || entry.binaryMeta?.sha256;
    if (typeof expectedSha === 'string' && expectedSha.length === 64) {
      const actualSha = crypto.createHash('sha256').update(binary).digest('hex');
      if (actualSha !== expectedSha.toLowerCase()) {
        entry.resolve({
          ok: false,
          error: {
            code: ERROR_CODES.ERR_INTERNAL,
            message: 'Binary payload SHA-256 checksum mismatch.',
          },
        });
        return;
      }
    }

    entry.resolve({
      ok: true,
      data: res.data ?? null,
      error: null,
      binary,
      binaryMeta: entry.binaryMeta,
    });
  }

  #tickHeartbeat() {
    const session = this.activeSession;
    if (!session || session.closed || !session.authenticated) return;

    const now = Date.now();
    if (now - session.lastPongAt > this.heartbeatTimeoutMs) {
      this.#closeSession(session, 1001, 'Heartbeat timeout');
      return;
    }

    session.pingSentAt = now;
    const payload = Buffer.allocUnsafe(8);
    payload.writeBigUInt64BE(BigInt(now), 0);
    this.#writeSocket(session, encodePingFrame(payload));
  }

  #sendAuthErrorAndClose(session, code, message, wsCode) {
    this.#writeSocket(
      session,
      encodeTextFrame(
        JSON.stringify({
          type: WS_MESSAGE_TYPES.AUTH_ERROR,
          code,
          message,
        }),
      ),
    );
    this.#closeSession(session, wsCode, message);
  }

  #closeSession(session, code, reason, { immediateDestroy = false } = {}) {
    if (session.closed) {
      if (immediateDestroy && !session.socket.destroyed) {
        session.socket.destroy();
      }
      return;
    }
    session.closed = true;
    if (session.authTimer) {
      clearTimeout(session.authTimer);
      session.authTimer = null;
    }
    if (!session.socket.destroyed) {
      try {
        session.socket.write(encodeCloseFrame(code, reason));
      } catch {
        // Ignore write-after-close
      }
      session.socket.end();
      if (immediateDestroy) {
        session.socket.destroy();
      } else {
        setTimeout(() => {
          if (!session.socket.destroyed) session.socket.destroy();
        }, 200).unref?.();
      }
    }
    this.#cleanupSession(session);
  }

  #cleanupSession(session) {
    session.closed = true;
    this.sessions.delete(session);
    if (session.authTimer) {
      clearTimeout(session.authTimer);
      session.authTimer = null;
    }
    if (this.activeSession === session) {
      this.activeSession = null;
      this.lastDeviceStatus = null;
      this.#failAllPending(ERROR_CODES.ERR_DEVICE_OFFLINE, 'Device disconnected.');
      this.emit('device_disconnected', { deviceId: session.deviceId });
    }
  }

  #failAllPending(code, message) {
    for (const [id, entry] of this.pendingCommands.entries()) {
      clearTimeout(entry.timer);
      this.pendingCommands.delete(id);
      entry.resolve({
        ok: false,
        error: { code, message },
      });
    }
  }
}
