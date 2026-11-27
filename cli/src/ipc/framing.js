const MAX_IPC_LINE_BYTES = 128 * 1024 * 1024;

/**
 * Attaches an incremental NDJSON reader to a net.Socket without quadratic string concatenation.
 */
export function attachJsonLineReader(socket, onMessage, onError) {
  let chunks = [];
  let totalBytes = 0;
  let poisoned = false;

  socket.on('data', (chunk) => {
    if (poisoned) return;
    totalBytes += chunk.length;
    if (totalBytes > MAX_IPC_LINE_BYTES) {
      chunks = [];
      totalBytes = 0;
      poisoned = true;
      onError?.(new Error('IPC message exceeds maximum size.'));
      return;
    }

    chunks.push(chunk);
    let buf = chunks.length === 1 ? chunks[0] : Buffer.concat(chunks, totalBytes);
    let nlIdx;
    let start = 0;

    while ((nlIdx = buf.indexOf(0x0a, start)) !== -1) {
      const lineBuf = buf.subarray(start, nlIdx);
      start = nlIdx + 1;
      if (lineBuf.length === 0) continue;
      try {
        const parsed = JSON.parse(lineBuf.toString('utf8'));
        onMessage(parsed);
      } catch (err) {
        onError?.(err);
      }
    }

    if (start > 0) {
      const rem = buf.subarray(start);
      chunks = rem.length > 0 ? [Buffer.from(rem)] : [];
      totalBytes = rem.length;
    }
  });
}

export function writeJsonLine(socket, obj) {
  if (!socket.destroyed) {
    socket.write(`${JSON.stringify(obj)}\n`);
  }
}
