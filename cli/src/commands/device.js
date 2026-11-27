import { sendIpcCommand } from '../ipc/client.js';
import { ERROR_CODES, ProtocolError } from '../protocol/schema.js';
import {
  dispatchDeviceCommand,
  parseCommandArgs,
  parseTimeoutMs,
  printResult,
} from './helpers.js';

export async function runLaunchCommand(args) {
  const { values } = parseCommandArgs(args, {
    package: { type: 'string' },
    component: { type: 'string' },
  });
  if (values.help) {
    process.stdout.write('Usage: droidpilot launch (--package <pkg> | --component <pkg/activity>) [--json]\n');
    return;
  }
  if (!values.package && !values.component) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, 'launch requires --package or --component.');
  }

  const res = await dispatchDeviceCommand({
    action: 'launch',
    params: {
      packageName: values.package || null,
      component: values.component || null,
    },
    timeoutMs: parseTimeoutMs(values.timeout),
  });

  printResult({
    json: values.json,
    data: res.data || {},
    lines: [`Launched ${values.component || values.package}`],
  });
}

export async function runOpenUrlCommand(args) {
  const { values } = parseCommandArgs(args, {
    url: { type: 'string' },
  });
  if (values.help) {
    process.stdout.write('Usage: droidpilot open-url --url "<https://...>" [--json]\n');
    return;
  }
  if (!values.url) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, 'open-url requires --url.');
  }

  const res = await dispatchDeviceCommand({
    action: 'open_url',
    params: { url: values.url },
    timeoutMs: parseTimeoutMs(values.timeout),
  });

  printResult({
    json: values.json,
    data: res.data || { url: values.url },
    lines: [`Opened URL on device: ${values.url}`],
  });
}

export async function runClipboardCommand(args) {
  const { values, positionals } = parseCommandArgs(
    args,
    { text: { type: 'string' } },
    true,
  );
  if (values.help) {
    process.stdout.write('Usage: droidpilot clipboard <get|set> [--text "..."] [--json]\n');
    return;
  }

  const action = positionals[0];
  if (action !== 'get' && action !== 'set') {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, 'clipboard requires subcommand "get" or "set".');
  }
  if (action === 'set' && values.text === undefined) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, 'clipboard set requires --text.');
  }

  const res = await dispatchDeviceCommand({
    action: 'clipboard',
    params: {
      action,
      text: values.text,
    },
    timeoutMs: parseTimeoutMs(values.timeout),
  });

  printResult({
    json: values.json,
    data: res.data || {},
    lines: [action === 'get' ? String(res.data?.text ?? '') : 'Clipboard updated.'],
  });
}

export async function runDeviceInfoCommand(args) {
  const { values } = parseCommandArgs(args, {});
  if (values.help) {
    process.stdout.write('Usage: droidpilot device-info [--json]\n');
    return;
  }

  const res = await dispatchDeviceCommand({
    action: 'device_info',
    params: {},
    timeoutMs: parseTimeoutMs(values.timeout),
  });

  const info = res.data || {};
  const screenText = info.screen ? `${info.screen.width}x${info.screen.height} (${info.screen.densityDpi}dpi)` : 'unknown';
  printResult({
    json: values.json,
    data: info,
    lines: [
      `Device:         ${info.deviceName || 'unknown'} (SDK ${info.sdkInt ?? '?'})`,
      `Screen:         ${screenText}`,
      `Battery:        ${info.batteryLevel ?? '?'}%`,
      `Active app:     ${info.activePackage || 'unknown'}`,
      `Paused:         ${info.paused ? 'yes' : 'no'}`,
    ],
  });
}

export async function runStatusCommand(args) {
  const { values } = parseCommandArgs(args, {});
  if (values.help) {
    process.stdout.write('Usage: droidpilot status [--json]\n');
    return;
  }

  const res = await sendIpcCommand({
    action: 'daemon.status',
    timeoutMs: parseTimeoutMs(values.timeout),
  });
  if (!res.ok) {
    const err = res.error || { code: ERROR_CODES.ERR_INTERNAL, message: 'Failed to query daemon status.' };
    throw new ProtocolError(err.code, err.message);
  }

  const st = res.data;
  const dev = st.connectedDevice;
  printResult({
    json: values.json,
    data: st,
    lines: [
      `Daemon running: yes (PID ${st.pid})`,
      `WebSocket:      ${st.wsHost}:${st.wsPort}`,
      `Device:         ${dev ? `${dev.deviceName} (${dev.deviceId}, SDK ${dev.sdkInt ?? '?'})` : 'none connected'}`,
      ...(dev?.latencyMs != null ? [`Latency:        ${dev.latencyMs}ms`] : []),
    ],
  });
}

export async function runStopCommand(args) {
  const { values } = parseCommandArgs(args, {});
  if (values.help) {
    process.stdout.write('Usage: droidpilot stop [--json]\n');
    return;
  }

  const res = await sendIpcCommand({
    action: 'daemon.stop',
    timeoutMs: parseTimeoutMs(values.timeout),
  });
  if (!res.ok) {
    const err = res.error || { code: ERROR_CODES.ERR_INTERNAL, message: 'Failed to stop daemon.' };
    throw new ProtocolError(err.code, err.message);
  }

  printResult({
    json: values.json,
    data: res.data,
    lines: [`Stopped DroidPilot daemon (PID ${res.data?.pid}).`],
  });
}
