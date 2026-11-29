import assert from 'node:assert/strict';
import test from 'node:test';
import {
  AuthManager,
  computeAuthHmac,
  deriveSessionSecret,
  generatePairingCode,
  verifyAuthHmac,
} from '../src/auth/hmac.js';
import { ERROR_CODES } from '../src/protocol/schema.js';

test('generatePairingCode produces XXXX-XXXX unambiguous format', () => {
  const code = generatePairingCode();
  assert.match(code, /^[ABCDEFGHJKLMNPQRSTUVWXYZ23456789]{4}-[ABCDEFGHJKLMNPQRSTUVWXYZ23456789]{4}$/);
});

test('HMAC challenge-response pairs once, rotates to session token, rejects reuse, and supports issuing extra device codes', () => {
  const auth = new AuthManager({ pairingCode: 'K9M4-P2X7', maxChallengeAgeSec: 15 });
  const nowSec = 1_800_000_000;
  const nowMs = nowSec * 1000;

  const ch1 = auth.createChallenge(nowSec);
  const hmac1 = computeAuthHmac('K9M4-P2X7', ch1.nonce, 'device-abc', ch1.serverTs);
  assert.equal(verifyAuthHmac('K9M4-P2X7', ch1.nonce, 'device-abc', ch1.serverTs, hmac1), true);

  const res1 = auth.verifyResponse(ch1, { deviceId: 'device-abc', hmac: hmac1 }, nowMs);
  assert.equal(res1.ok, true);
  assert.equal(res1.reauthenticated, false);
  assert.match(res1.sessionToken, /^[0-9a-f]{64}$/);
  assert.equal(auth.getPairingCode(), null);

  // Pairing code cannot be reused after first successful authentication
  const ch2 = auth.createChallenge(nowSec + 1);
  const reuseHmac = computeAuthHmac('K9M4-P2X7', ch2.nonce, 'attacker-xyz', ch2.serverTs);
  const reuseRes = auth.verifyResponse(ch2, { deviceId: 'attacker-xyz', hmac: reuseHmac }, nowMs + 1000);
  assert.equal(reuseRes.ok, false);
  assert.equal(reuseRes.code, ERROR_CODES.ERR_AUTH_FAILED);

  // Paired device reconnects using SHA256(sessionToken)
  const sessionSecret = deriveSessionSecret(res1.sessionToken);
  const ch3 = auth.createChallenge(nowSec + 2);
  const sessionHmac = computeAuthHmac(sessionSecret, ch3.nonce, 'device-abc', ch3.serverTs);
  const res3 = auth.verifyResponse(ch3, { deviceId: 'device-abc', hmac: sessionHmac }, nowMs + 2000);
  assert.equal(res3.ok, true);
  assert.equal(res3.reauthenticated, true);
  assert.equal(res3.sessionToken, res1.sessionToken);

  // Issue a new single-use pairing code for a second device (e.g. Windows PC)
  const code2 = auth.issuePairingCode();
  assert.equal(auth.getAvailablePairingCount(), 1);
  const ch4 = auth.createChallenge(nowSec + 3);
  const winHmac = computeAuthHmac(code2, ch4.nonce, 'win-desktop-1', ch4.serverTs);
  const res4 = auth.verifyResponse(ch4, { deviceId: 'win-desktop-1', hmac: winHmac }, nowMs + 3000);
  assert.equal(res4.ok, true);
  assert.equal(res4.reauthenticated, false);
  assert.notEqual(res4.sessionToken, res1.sessionToken);
  assert.equal(auth.getAvailablePairingCount(), 0);
});

test('rejects expired challenges, invalid HMACs, and enforces backoff after repeated failures', () => {
  const auth = new AuthManager({ pairingCode: 'ABCD-2345', maxChallengeAgeSec: 10 });
  const nowSec = 1_800_000_000;

  const ch = auth.createChallenge(nowSec);
  const validHmac = computeAuthHmac('ABCD-2345', ch.nonce, 'dev-1', ch.serverTs);

  // Expired by 20s
  const expired = auth.verifyResponse(ch, { deviceId: 'dev-1', hmac: validHmac }, (nowSec + 20) * 1000);
  assert.equal(expired.ok, false);

  // 2 more failures trigger rate-limit backoff
  const ch2 = auth.createChallenge(nowSec + 25);
  auth.verifyResponse(ch2, { deviceId: 'dev-1', hmac: '0'.repeat(64) }, (nowSec + 25) * 1000);
  const third = auth.verifyResponse(ch2, { deviceId: 'dev-1', hmac: 'f'.repeat(64) }, (nowSec + 25) * 1000);
  assert.equal(third.ok, false);
  assert.ok(third.retryAfterMs >= 1000);

  // Even a valid HMAC is temporarily blocked during backoff window
  const blocked = auth.verifyResponse(ch2, { deviceId: 'dev-1', hmac: computeAuthHmac('ABCD-2345', ch2.nonce, 'dev-1', ch2.serverTs) }, (nowSec + 25) * 1000 + 100);
  assert.equal(blocked.ok, false);
  assert.match(blocked.message, /Too many failed auth attempts/);
});

test('prevents replay of a previously succeeded challenge nonce and rejects malformed challenges', () => {
  const auth = new AuthManager({ pairingCode: 'WXYZ-2345', maxChallengeAgeSec: 15 });
  const nowSec = 1_800_000_000;
  const nowMs = nowSec * 1000;

  const ch = auth.createChallenge(nowSec);
  const hmac = computeAuthHmac('WXYZ-2345', ch.nonce, 'dev-1', ch.serverTs);
  const first = auth.verifyResponse(ch, { deviceId: 'dev-1', hmac }, nowMs);
  assert.equal(first.ok, true);

  const sessionSecret = deriveSessionSecret(first.sessionToken);
  const replayHmac = computeAuthHmac(sessionSecret, ch.nonce, 'dev-1', ch.serverTs);
  const replay = auth.verifyResponse(ch, { deviceId: 'dev-1', hmac: replayHmac }, nowMs + 1000);
  assert.equal(replay.ok, false);
  assert.match(replay.message, /nonce already used/i);

  const malformed = auth.verifyResponse({ nonce: '', serverTs: nowSec }, { deviceId: 'dev-1', hmac: '0'.repeat(64) }, nowMs + 1000);
  assert.equal(malformed.ok, false);
});
