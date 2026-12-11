import test from 'node:test';
import assert from 'node:assert/strict';

if (typeof globalThis.document === 'undefined') {
  globalThis.document = {
    getElementById: () => null
  };
}

import {
  getState,
  setReadOnlyMode,
  isReadOnlyMode,
  addElement,
  updateElement,
  deleteSelectedElements,
  setElementProperty,
  setSelectedElementIds,
  undo,
  redo,
  clearHistory,
  resetCanvas
} from '../js/core/state.js';
import { setTool, toggleLock } from '../js/features/tools/tool-manager.js';
import { applyMembershipUpdateToState } from '../js/features/ui/collab-auth-ui.js';

function resetTestCanvas() {
  setReadOnlyMode(false);
  resetCanvas();
  clearHistory();
  setTool('selection');
}

test('applyMembershipUpdateToState updates current user role on EDITOR <-> VIEWER changes', () => {
  const user = { id: 'u-bob', username: 'bob' };
  const room = { id: 'room-1', name: 'Sprint', role: 'EDITOR' };

  const downgraded = applyMembershipUpdateToState(user, room, {
    roomId: 'room-1',
    userId: 'u-bob',
    username: 'bob',
    role: 'VIEWER',
    action: 'ROLE_UPDATED'
  });

  assert.equal(downgraded.roleChanged, true);
  assert.equal(downgraded.previousRole, 'EDITOR');
  assert.equal(downgraded.currentRole, 'VIEWER');
  assert.equal(downgraded.nextRoom.role, 'VIEWER');
  assert.equal(downgraded.memberRemovedForCurrentUser, false);

  const promoted = applyMembershipUpdateToState(user, downgraded.nextRoom, {
    roomId: 'room-1',
    userId: 'u-bob',
    username: 'bob',
    role: 'EDITOR',
    action: 'ROLE_UPDATED'
  });

  assert.equal(promoted.roleChanged, true);
  assert.equal(promoted.previousRole, 'VIEWER');
  assert.equal(promoted.currentRole, 'EDITOR');
  assert.equal(promoted.nextRoom.role, 'EDITOR');
});

test('applyMembershipUpdateToState ignores other rooms and preserves role on collaborator updates', () => {
  const user = { id: 'u-bob', username: 'bob' };
  const room = { id: 'room-1', name: 'Sprint', role: 'EDITOR' };

  const wrongRoom = applyMembershipUpdateToState(user, room, {
    roomId: 'room-other',
    userId: 'u-bob',
    role: 'VIEWER',
    action: 'ROLE_UPDATED'
  });
  assert.equal(wrongRoom.roleChanged, false);
  assert.equal(wrongRoom.nextRoom.role, 'EDITOR');

  const otherMember = applyMembershipUpdateToState(user, room, {
    roomId: 'room-1',
    userId: 'u-carol',
    username: 'carol',
    role: 'VIEWER',
    action: 'ROLE_UPDATED'
  });
  assert.equal(otherMember.roleChanged, false);
  assert.equal(otherMember.nextRoom.role, 'EDITOR');

  const evictedSelf = applyMembershipUpdateToState(user, room, {
    roomId: 'room-1',
    userId: 'u-bob',
    username: 'bob',
    role: 'VIEWER',
    action: 'MEMBER_REMOVED'
  });
  assert.equal(evictedSelf.memberRemovedForCurrentUser, true);
  assert.equal(evictedSelf.nextRoom, null);
});

test('VIEWER read-only mode disables drawing/editing tools and state mutations, and promotion re-enables them', () => {
  resetTestCanvas();

  addElement({
    id: 'el-1',
    type: 'rectangle',
    x: 10,
    y: 20,
    width: 100,
    height: 80,
    strokeColor: '#1e1e24',
    version: 1
  });
  setTool('rectangle');
  toggleLock();
  assert.equal(getState().activeTool.type, 'rectangle');
  assert.equal(getState().activeTool.locked, true);

  // Simulate downgrade to VIEWER
  setReadOnlyMode(true);
  assert.equal(isReadOnlyMode(), true);
  assert.equal(getState().activeTool.type, 'selection');
  assert.equal(getState().activeTool.locked, false);

  // Blocked actions while VIEWER
  setTool('rectangle');
  assert.equal(getState().activeTool.type, 'selection');
  assert.equal(toggleLock(), false);
  assert.equal(addElement({ id: 'el-blocked', type: 'rectangle', x: 0, y: 0, width: 10, height: 10 }), null);
  assert.equal(updateElement('el-1', { x: 999 }), false);
  assert.equal(getState().elements.find(e => e.id === 'el-1').x, 10);

  setSelectedElementIds(['el-1']);
  assert.equal(deleteSelectedElements(), false);
  assert.equal(getState().elements.length, 1);
  assert.equal(setElementProperty('strokeColor', '#ff0000'), false);
  assert.equal(undo(), false);
  assert.equal(redo(), false);

  // Allowed viewing/navigation actions while VIEWER
  setTool('hand');
  assert.equal(getState().activeTool.type, 'hand');
  setTool('selection');
  assert.equal(getState().activeTool.type, 'selection');

  // Simulate promotion back to EDITOR
  setReadOnlyMode(false);
  assert.equal(isReadOnlyMode(), false);
  setTool('rectangle');
  assert.equal(getState().activeTool.type, 'rectangle');
  assert.equal(updateElement('el-1', { x: 45 }), true);
  assert.equal(getState().elements.find(e => e.id === 'el-1').x, 45);
});
