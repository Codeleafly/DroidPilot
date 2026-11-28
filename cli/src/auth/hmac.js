import crypto from 'node:crypto';
import { ERROR_CODES } from '../protocol/schema.js';

const CODE_ALPHABET = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';

/**
 * Generates an 8-character single-use pairing code formatted as XXXX-XXXX.
 */
export function generatePairingCode() {
  let raw = '';
  for (let i = 0; i < 8; i++) {
    raw += CODE_ALPHABET[crypto.randomInt(0, CODE_ALPHABET.length)];
  }
  return `${raw.slice(0, 4)}-${raw.slice(4)}`;
}

export function generateNonce() {
  return crypto.randomBytes(32).toString('hex');
}

export function generateSessionToken() {
  return crypto.randomBytes(32).toString('hex');
}

export function deriveSessionSecret(sessionToken) {
  return crypto.createHash('sha256').update(sessionToken, 'utf8').digest('hex');
}

export function computeAuthHmac(secret, nonce, deviceId, serverTs) {
  const payload = `${nonce}:${deviceId}:${serverTs}`;
  return crypto.createHmac('sha256', Buffer.from(secret, 'utf8')).update(payload, 'utf8').digest('hex');
}

/**
 * Constant-time verification of a hex-encoded HMAC-SHA256 signature.
 */
export function verifyAuthHmac(secret, nonce, deviceId, serverTs, receivedHex) {
  if (typeof secret !== 'string' || secret.length === 0) return false;
  if (typeof receivedHex !== 'string' || !/^[0-9a-fA-F]{64}$/.test(receivedHex)) return false;

  const expectedBuf = Buffer.from(computeAuthHmac(secret, nonce, deviceId, serverTs), 'hex');
  const receivedBuf = Buffer.from(receivedHex.toLowerCase(), 'hex');
  if (expectedBuf.length !== receivedBuf.length) return false;
  return crypto.timingSafeEqual(expectedBuf, receivedBuf);
}

/**
 * Manages single-use pairing codes, per-device ephemeral session token rotation,
 * and failed-attempt rate-limit backoff for multi-device sessions.
 */
export class AuthManager {
  constructor({ pairingCode = generatePairingCode(), maxChallengeAgeSec = 15 } = {}) {
    this.activePairingCodes = new Set();
    if (pairingCode) {
      this.activePairingCodes.add(pairingCode);
    }
    this.pairedDevices = new Map();
    this.maxChallengeAgeSec = maxChallengeAgeSec;
    this.failedAttempts = 0;
    this.blockedUntilMs = 0;
    this.usedNonces = new Set();
  }

  #markNonceUsed(nonce) {
    this.usedNonces.add(nonce);
    if (this.usedNonces.size > 2048) {
      const oldest = this.usedNonces.values().next().value;
      if (oldest !== undefined) this.usedNonces.delete(oldest);
    }
  }

  /**
   * Issues a new single-use pairing code (for adding another device while running).
   */
  issuePairingCode() {
    const code = generatePairingCode();
    this.activePairingCodes.add(code);
    return code;
  }

  getPairingCode() {
    const next = this.activePairingCodes.values().next();
    return next.done ? null : next.value;
  }

  getAvailablePairingCount() {
    return this.activePairingCodes.size;
  }

  createChallenge(nowSec = Math.floor(Date.now() / 1000)) {
    return {
      type: 'auth_challenge',
      nonce: generateNonce(),
      serverTs: nowSec,
    };
  }

  getBackoffRemainingMs(nowMs = Date.now()) {
    return Math.max(0, this.blockedUntilMs - nowMs);
  }

  verifyResponse(challenge, response, nowMs = Date.now()) {
    const remaining = this.getBackoffRemainingMs(nowMs);
    if (remaining > 0) {
      return {
        ok: false,
        code: ERROR_CODES.ERR_AUTH_FAILED,
        message: `Too many failed auth attempts. Retry in ${remaining}ms.`,
        retryAfterMs: remaining,
      };
    }

    if (
      !challenge ||
      typeof challenge.nonce !== 'string' ||
      challenge.nonce.length === 0 ||
      !Number.isInteger(challenge.serverTs) ||
      !response ||
      typeof response.deviceId !== 'string' ||
      !response.deviceId
    ) {
      return this.#recordFailure(nowMs, 'Missing deviceId or challenge context.');
    }

    if (this.usedNonces.has(challenge.nonce)) {
      return this.#recordFailure(nowMs, 'Authentication challenge nonce already used.');
    }

    const nowSec = Math.floor(nowMs / 1000);
    if (Math.abs(nowSec - challenge.serverTs) > this.maxChallengeAgeSec) {
      return this.#recordFailure(nowMs, 'Authentication challenge expired.');
    }

    // 1. Check existing paired device session secret for seamless reconnects
    const existingSession = this.pairedDevices.get(response.deviceId);
    if (
      existingSession &&
      verifyAuthHmac(existingSession.sessionSecret, challenge.nonce, response.deviceId, challenge.serverTs, response.hmac)
    ) {
      this.#markNonceUsed(challenge.nonce);
      this.failedAttempts = 0;
      this.blockedUntilMs = 0;
      return {
        ok: true,
        reauthenticated: true,
        sessionToken: existingSession.sessionToken,
      };
    }

    // 2. Check active single-use pairing codes
    for (const candidateCode of this.activePairingCodes) {
      if (verifyAuthHmac(candidateCode, challenge.nonce, response.deviceId, challenge.serverTs, response.hmac)) {
        this.#markNonceUsed(challenge.nonce);
        this.activePairingCodes.delete(candidateCode);
        const sessionToken = generateSessionToken();
        const sessionSecret = deriveSessionSecret(sessionToken);
        this.pairedDevices.set(response.deviceId, { sessionToken, sessionSecret });
        this.failedAttempts = 0;
        this.blockedUntilMs = 0;
        return {
          ok: true,
          reauthenticated: false,
          sessionToken,
        };
      }
    }

    const reason = this.activePairingCodes.size === 0
      ? 'Invalid session credentials or pairing code already consumed.'
      : 'Invalid HMAC signature.';
    return this.#recordFailure(nowMs, reason);
  }

  #recordFailure(nowMs, message) {
    this.failedAttempts += 1;
    if (this.failedAttempts >= 3) {
      const backoffMs = Math.min(30_000, 1000 * 2 ** (this.failedAttempts - 3));
      this.blockedUntilMs = nowMs + backoffMs;
    }
    return {
      ok: false,
      code: ERROR_CODES.ERR_AUTH_FAILED,
      message,
      retryAfterMs: this.getBackoffRemainingMs(nowMs),
    };
  }
}
