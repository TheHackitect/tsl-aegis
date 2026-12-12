import os from 'os';
import path from 'path';
import fs from 'fs';
import { describe, it, expect } from 'vitest';
import {
  computeDeviceSignature,
  mapBrowserKeyToXdo,
  mapBrowserKeyToSendKeys,
  DesktopClientAgent,
} from './agent';

describe('TSL Aegis Desktop Client Agent', () => {
  it('computes deterministic HMAC-SHA256 signatures matching server canonical format', () => {
    const sig1 = computeDeviceSignature('secret123', 'post', '/api/v1/device/telemetry', '1700000000', 'abc123', '{"a":1}');
    const sig2 = computeDeviceSignature('secret123', 'POST', '/api/v1/device/telemetry', '1700000000', 'abc123', '{"a":1}');
    expect(sig1).toBe(sig2);
    expect(sig1).toMatch(/^[0-9a-f]{64}$/);
  });

  it('maps function keys, arrows, and special keys for Linux xdotool and Windows SendKeys', () => {
    expect(mapBrowserKeyToXdo('Enter')).toBe('Return');
    expect(mapBrowserKeyToXdo('F12')).toBe('F12');
    expect(mapBrowserKeyToXdo('Meta')).toBe('Super_L');
    expect(mapBrowserKeyToXdo('PageUp')).toBe('Prior');
    expect(mapBrowserKeyToSendKeys('Enter')).toBe('{ENTER}');
    expect(mapBrowserKeyToSendKeys('F5')).toBe('{F5}');
    expect(mapBrowserKeyToSendKeys('Delete')).toBe('{DELETE}');
  });

  it('collects real system telemetry and manages unenrolled status cleanly', () => {
    const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'aegis-dc-test-'));
    const agent = new DesktopClientAgent(tmpDir);
    expect(agent.isEnrolled()).toBe(false);
    const snap = agent.collectTelemetry();
    expect(snap.ramTotalMB).toBeGreaterThan(0);
    expect(snap.hostname.length).toBeGreaterThan(0);
    agent.stop();
    fs.rmSync(tmpDir, { recursive: true, force: true });
  });
});
