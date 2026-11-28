import crypto from 'node:crypto';
import fs from 'node:fs/promises';
import path from 'node:path';
import { DEFAULT_FILES_DIR, MAX_WS_PAYLOAD_BYTES, resolveOutDir } from '../config.js';
import { ERROR_CODES, ProtocolError } from '../protocol/schema.js';
import {
  dispatchDeviceCommand,
  parseCommandArgs,
  parseTimeoutMs,
  printResult,
} from './helpers.js';

export const FILES_HELP = `Usage: omnipilot files <ls|read|write|mkdir> [options]

Manage files on the connected device (all-files in github flavor / desktop root, SAF folder in play flavor).

Subcommands:
  ls     [--path "<dir>"] [--target <dev>]
  read   --path "<remote_file>" [--out <local_file>] [--out-dir ./files_omniC] [--target <dev>]
  write  --in <local_file> --path "<remote_file>" [--target <dev>]
  mkdir  --path "<dir>" [--target <dev>]
`;

export async function runFilesCommand(args) {
  if (args.length === 0 || args[0] === '--help' || args[0] === '-h') {
    process.stdout.write(FILES_HELP);
    return;
  }

  const [sub, ...rest] = args;
  switch (sub) {
    case 'ls': {
      const { values } = parseCommandArgs(rest, { path: { type: 'string', default: '' } });
      if (values.help) {
        process.stdout.write('Usage: omnipilot files ls [--path "<dir>"] [--target <dev>] [--json]\n');
        return;
      }
      const res = await dispatchDeviceCommand({
        action: 'files.ls',
        target: values.target,
        params: { path: values.path },
        timeoutMs: parseTimeoutMs(values.timeout),
      });
      const entries = Array.isArray(res.data?.entries) ? res.data.entries : [];
      printResult({
        json: values.json,
        data: { path: res.data?.path ?? values.path, entries },
        lines: entries.map((e) => `${e.isDir ? 'd' : '-'}  ${String(e.size ?? 0).padStart(10)}  ${e.name}`),
      });
      break;
    }

    case 'read': {
      const { values } = parseCommandArgs(rest, {
        path: { type: 'string' },
        out: { type: 'string' },
        'out-dir': { type: 'string', default: DEFAULT_FILES_DIR },
      });
      if (values.help) {
        process.stdout.write('Usage: omnipilot files read --path "<remote_file>" [--out <local_path>] [--out-dir ./files_omniC] [--target <dev>] [--json]\n');
        return;
      }
      if (!values.path) {
        throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, 'files read requires --path.');
      }

      const res = await dispatchDeviceCommand({
        action: 'files.read',
        target: values.target,
        params: { path: values.path },
        timeoutMs: parseTimeoutMs(values.timeout, 30_000),
      });

      const payload = res.binary ?? Buffer.alloc(0);
      let destPath;
      if (values.out) {
        destPath = path.resolve(process.cwd(), values.out);
      } else {
        const outDir = resolveOutDir(values['out-dir'], DEFAULT_FILES_DIR);
        const normalizedRemote = values.path.replace(/\\/g, '/').replace(/\/+$/, '');
        const remoteBase = path.posix.basename(normalizedRemote);
        if (!remoteBase || remoteBase === '.' || remoteBase === '..') {
          throw new ProtocolError(
            ERROR_CODES.ERR_INVALID_PAYLOAD,
            `Unsafe remote filename "${values.path}"; pass --out <local_path> explicitly.`,
          );
        }
        destPath = path.resolve(outDir, remoteBase);
        const rel = path.relative(outDir, destPath);
        if (!rel || rel.startsWith('..') || path.isAbsolute(rel)) {
          throw new ProtocolError(
            ERROR_CODES.ERR_INVALID_PAYLOAD,
            `Destination path "${destPath}" escapes --out-dir "${outDir}".`,
          );
        }
      }

      await fs.mkdir(path.dirname(destPath), { recursive: true });
      await fs.writeFile(destPath, payload);

      printResult({
        json: values.json,
        data: { remote_path: values.path, local_path: destPath, bytes: payload.length },
        lines: [`Downloaded ${values.path} -> ${destPath} (${payload.length} bytes)`],
      });
      break;
    }

    case 'write': {
      const { values } = parseCommandArgs(rest, {
        in: { type: 'string' },
        path: { type: 'string' },
      });
      if (values.help) {
        process.stdout.write('Usage: omnipilot files write --in <local_file> --path "<remote_file>" [--target <dev>] [--json]\n');
        return;
      }
      if (!values.in || !values.path) {
        throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, 'files write requires both --in and --path.');
      }

      const localPath = path.resolve(process.cwd(), values.in);
      let bytes;
      try {
        bytes = await fs.readFile(localPath);
      } catch (err) {
        throw new ProtocolError(
          ERROR_CODES.ERR_INVALID_PAYLOAD,
          `Cannot read local file "${localPath}": ${err.message}`,
        );
      }
      if (bytes.length > MAX_WS_PAYLOAD_BYTES) {
        throw new ProtocolError(
          ERROR_CODES.ERR_INVALID_PAYLOAD,
          `File "${localPath}" (${bytes.length} bytes) exceeds max WebSocket payload (${MAX_WS_PAYLOAD_BYTES} bytes).`,
        );
      }
      const sha256 = crypto.createHash('sha256').update(bytes).digest('hex');

      const res = await dispatchDeviceCommand({
        action: 'files.write',
        target: values.target,
        params: {
          path: values.path,
          byteLength: bytes.length,
          sha256,
        },
        binaryBuffer: bytes,
        binaryKind: 'file_upload',
        binaryMime: 'application/octet-stream',
        timeoutMs: parseTimeoutMs(values.timeout, 30_000),
      });

      printResult({
        json: values.json,
        data: res.data || { path: values.path, bytesWritten: bytes.length },
        lines: [`Uploaded ${localPath} -> ${values.path} (${bytes.length} bytes)`],
      });
      break;
    }

    case 'mkdir': {
      const { values } = parseCommandArgs(rest, { path: { type: 'string' } });
      if (values.help) {
        process.stdout.write('Usage: omnipilot files mkdir --path "<dir>" [--target <dev>] [--json]\n');
        return;
      }
      if (!values.path) {
        throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, 'files mkdir requires --path.');
      }

      const res = await dispatchDeviceCommand({
        action: 'files.mkdir',
        target: values.target,
        params: { path: values.path },
        timeoutMs: parseTimeoutMs(values.timeout),
      });

      printResult({
        json: values.json,
        data: res.data || { path: values.path, created: true },
        lines: [`Created directory: ${values.path}`],
      });
      break;
    }

    default:
      throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `Unknown files subcommand "${sub}". Use ls, read, write, or mkdir.`);
  }
}
