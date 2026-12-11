import test from 'node:test';
import assert from 'node:assert/strict';
import { buildInviteUrl } from '../js/features/ui/collab-auth-ui.js';

test('buildInviteUrl generates full room and invite query parameters without stripping token', () => {
  const result = buildInviteUrl(
    'http://localhost:3000/?room=room-old-123#hash',
    'room-1234-abcd',
    'secret-invite-token_xyz-123'
  );

  const parsed = new URL(result);
  assert.equal(parsed.origin, 'http://localhost:3000');
  assert.equal(parsed.pathname, '/');
  assert.equal(parsed.hash, '');
  assert.equal(parsed.searchParams.get('room'), 'room-1234-abcd');
  assert.equal(parsed.searchParams.get('invite'), 'secret-invite-token_xyz-123');
});

test('buildInviteUrl throws when roomId or invite token is missing', () => {
  assert.throws(() => buildInviteUrl('http://localhost:3000/', '', 'tok'));
  assert.throws(() => buildInviteUrl('http://localhost:3000/', 'room-1', ''));
  assert.throws(() => buildInviteUrl('http://localhost:3000/', 'room-1', undefined));
});

