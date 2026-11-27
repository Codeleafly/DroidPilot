import crypto from 'node:crypto';
import fs from 'node:fs/promises';
import net from 'node:net';
import path from 'node:path';
import { getDaemonStatePath, getIpcSocketPath, getStateDir } from '../config.js';
import { ERROR_CODES, ProtocolError, validateIpcRequest } from '../protocol/schema.js';
import { attachJsonLineReader, writeJsonLine } from './framing.js';

function verifyTokenConstantTime(expected, provided) {
  if (typeof expected !== 'string' || typeof provided !== 'string') return false;
  const a = Buffer.from(expected, 'utf8');
  const b = Buffer.from(provided, 'utf8');
  if (a.length !== b.length) return false;
  return crypto.timingSafeEqual(a, b);
}

export class IpcServer {
  constructor({
    wsServer,
    stateDir = getStateDir(),
    publicUrl = null,
    outDir = './screenshots_droidC',
    onStopRequested = null,
    onActivity = null,
  }) {
    this.wsServer = wsServer;
    this.stateDir = stateDir;
    this.stateFile = getDaemonStatePath(stateDir);
    this.socketPath = getIpcSocketPath(stateDir);
    this.ipcTcpPort = null;
    this.ipcToken = crypto.randomBytes(24).toString('hex');
    this.publicUrl = publicUrl;
    this.outDir = outDir;
    this.onStopRequested = onStopRequested;
    this.onActivity = onActivity;
    this.startedAt = new Date().toISOString();
    this.netServer = null;
  }

  async start() {
    await fs.mkdir(this.stateDir, { recursive: true, mode: 0o700 });
    await fs.mkdir(path.dirname(this.socketPath), { recursive: true });

    // Remove stale Unix socket if previous process crashed
    await fs.rm(this.socketPath, { force: true }).catch(() => {});

    this.netServer = net.createServer((socket) => this.#handleClient(socket));

    try {
      await this.#listen(this.socketPath);
      await fs.chmod(this.socketPath, 0o600).catch(() => {});
    } catch {
      // Fallback to ephemeral localhost TCP if Unix socket creation is blocked by OS/FS
      this.socketPath = null;
      await this.#listen({ host: '127.0.0.1', port: 0 });
      this.ipcTcpPort = this.netServer.address().port;
    }

    await this.writeStateFile();
    return {
      ipcSocketPath: this.socketPath,
      ipcTcpPort: this.ipcTcpPort,
      stateFile: this.stateFile,
      ipcToken: this.ipcToken,
    };
  }

  async writeStateFile() {
    const wsAddr = this.wsServer.address();
    const state = {
      pid: process.pid,
      ipcSocketPath: this.socketPath,
      ipcTcpPort: this.ipcTcpPort,
      ipcToken: this.ipcToken,
      wsHost: wsAddr?.address ?? null,
      wsPort: wsAddr?.port ?? null,
      publicUrl: this.publicUrl,
      outDir: this.outDir,
      startedAt: this.startedAt,
      connectedDevice: this.wsServer.getConnectedDevice(),
    };
    const tmp = `${this.stateFile}.${process.pid}.tmp`;
    await fs.writeFile(tmp, `${JSON.stringify(state, null, 2)}\n`, { mode: 0o600 });
    await fs.rename(tmp, this.stateFile);
  }

  async close() {
    if (this.netServer) {
      const srv = this.netServer;
      this.netServer = null;
      await new Promise((resolve) => srv.close(() => resolve()));
    }
    if (this.socketPath) {
      await fs.rm(this.socketPath, { force: true }).catch(() => {});
    }
    await fs.rm(this.stateFile, { force: true }).catch(() => {});
  }

  #listen(target) {
    return new Promise((resolve, reject) => {
      const onErr = (err) => {
        this.netServer.off('listening', onListen);
        reject(err);
      };
      const onListen = () => {
        this.netServer.off('error', onErr);
        resolve();
      };
      this.netServer.once('error', onErr);
      this.netServer.once('listening', onListen);
      if (typeof target === 'string') {
        this.netServer.listen(target);
      } else {
        this.netServer.listen(target.port, target.host);
      }
    });
  }

  #handleClient(socket) {
    attachJsonLineReader(
      socket,
      async (req) => {
        const id = req?.id ?? null;
        try {
          validateIpcRequest(req);
          if (!verifyTokenConstantTime(this.ipcToken, req.token)) {
            writeJsonLine(socket, {
              id,
              ok: false,
              error: { code: ERROR_CODES.ERR_AUTH_FAILED, message: 'Invalid IPC token.' },
            });
            return;
          }

          this.onActivity?.();

          if (req.action === 'daemon.status') {
            const wsAddr = this.wsServer.address();
            writeJsonLine(socket, {
              id,
              ok: true,
              data: {
                running: true,
                pid: process.pid,
                startedAt: this.startedAt,
                wsHost: wsAddr?.address ?? null,
                wsPort: wsAddr?.port ?? null,
                publicUrl: this.publicUrl,
                pairingAvailable: Boolean(this.wsServer.authManager.getPairingCode()),
                connectedDevice: this.wsServer.getConnectedDevice(),
              },
            });
            return;
          }

          if (req.action === 'daemon.stop') {
            writeJsonLine(socket, {
              id,
              ok: true,
              data: { stopping: true, pid: process.pid },
            });
            setImmediate(() => this.onStopRequested?.());
            return;
          }

          const binaryPayload = req.binaryBase64 ? Buffer.from(req.binaryBase64, 'base64') : null;
          const result = await this.wsServer.sendCommand(req.action, req.params ?? {}, {
            timeoutMs: req.timeoutMs,
            binaryPayload,
            binaryKind: req.binaryKind,
            binaryMime: req.binaryMime,
          });

          writeJsonLine(socket, {
            id,
            ok: result.ok,
            data: result.data ?? null,
            error: result.error ?? null,
            binaryBase64: result.binary ? result.binary.toString('base64') : undefined,
            binaryMeta: result.binaryMeta ?? undefined,
          });
        } catch (err) {
          const code = err instanceof ProtocolError ? err.code : ERROR_CODES.ERR_INTERNAL;
          writeJsonLine(socket, {
            id,
            ok: false,
            error: { code, message: err.message },
          });
        }
      },
      (err) => {
        writeJsonLine(socket, {
          id: null,
          ok: false,
          error: { code: ERROR_CODES.ERR_INVALID_PAYLOAD, message: err.message },
        });
      },
    );
  }
}
