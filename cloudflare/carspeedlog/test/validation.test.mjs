import test from 'node:test';
import assert from 'node:assert/strict';
import { normalizeLogPayload, validDeviceUid } from '../src/validation.js';

test('validDeviceUid accepts CSP prefix', () => {
  assert.equal(validDeviceUid('CSP-1234-ABCD-5678-EF90-1234'), true);
  assert.equal(validDeviceUid('GPK-1234-ABCD-5678-EF90-1234'), false);
});

test('normalizeLogPayload validates zip and metadata', () => {
  const fakeZip = new Uint8Array(24);
  fakeZip[0] = 0x50; fakeZip[1] = 0x4b; fakeZip[2] = 0x03; fakeZip[3] = 0x04;
  const b64 = Buffer.from(fakeZip).toString('base64');
  const out = normalizeLogPayload({
    schema: 1,
    installId: 'aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee',
    deviceUid: 'CSP-1234-ABCD-5678-EF90-1234',
    note: '点击查路线跳回首页',
    appVersion: '1.5.21',
    versionCode: 155,
    archiveBase64: b64
  });
  assert.equal(out.deviceUid, 'CSP-1234-ABCD-5678-EF90-1234');
  assert.equal(out.archiveName, 'CarSpeed-logs.zip');
});
