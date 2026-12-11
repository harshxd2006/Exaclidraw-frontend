// ============================================================================
// History Manager Module (Undo & Redo)
// Manages history stacks, state snapshots, and rollback/replay operations.
// Reference: packages/excalidraw/history.ts in Excalidraw
// ============================================================================

// Maximum number of undo states kept in memory.
export const MAX_HISTORY_ENTRIES = 100;

// Internal history stacks.
const undoStack = [];
const redoStack = [];

// Deep-clones an individual scene element.
export function cloneElement(element) {
  const clone = { ...element };
  if (Array.isArray(element.points)) {
    clone.points = element.points.map(pt => [...pt]);
  }
  if (Array.isArray(element.groupIds)) {
    clone.groupIds = [...element.groupIds];
  }
  return clone;
}

// Deep-clones an array of elements.
export function cloneElements(elements) {
  return elements.map(cloneElement);
}

// Compares two elements for content equality, ignoring version numbers so
// pure version bumps don't trigger unnecessary locks or diffs.
function areElementsContentEqual(a, b) {
  if (a === b) return true;
  if (!a || !b) return false;

  const keysA = Object.keys(a);
  const keysB = Object.keys(b);
  if (keysA.length !== keysB.length) return false;

  for (const key of keysA) {
    if (key === 'version') continue;
    if (!Object.prototype.hasOwnProperty.call(b, key)) return false;

    const valA = a[key];
    const valB = b[key];
    if (valA === valB) continue;

    if (typeof valA === 'object' && valA !== null && typeof valB === 'object' && valB !== null) {
      if (JSON.stringify(valA) !== JSON.stringify(valB)) return false;
    } else {
      return false;
    }
  }
  return true;
}

// Computes which element IDs were added, removed, or modified between two element arrays,
// and whether array ordering changed independently of element content.
function computeElementDiff(beforeElements, afterElements) {
  const beforeList = Array.isArray(beforeElements) ? beforeElements : [];
  const afterList = Array.isArray(afterElements) ? afterElements : [];

  const beforeMap = new Map(beforeList.filter(el => el && el.id).map(el => [el.id, el]));
  const afterMap = new Map(afterList.filter(el => el && el.id).map(el => [el.id, el]));

  const touchedIds = new Set();

  for (const [id, beforeEl] of beforeMap) {
    const afterEl = afterMap.get(id);
    if (!afterEl || !areElementsContentEqual(beforeEl, afterEl)) {
      touchedIds.add(id);
    }
  }

  for (const [id] of afterMap) {
    if (!beforeMap.has(id)) {
      touchedIds.add(id);
    }
  }

  let orderChanged = false;
  if (beforeList.length === afterList.length) {
    for (let i = 0; i < beforeList.length; i++) {
      if (beforeList[i]?.id !== afterList[i]?.id) {
        orderChanged = true;
        break;
      }
    }
  }

  return { touchedIds, orderChanged };
}

// Creates an immutable snapshot of elements and selection.
export function createSnapshot(state) {
  return {
    elements: cloneElements(state.elements),
    selectedElementIds: { ...state.selectedElementIds },
    touchedIds: null,
    orderChanged: false,
    pendingCapture: false
  };
}

// Records the current state as an undo snapshot before a mutation occurs.
export function recordSnapshot(state) {
  const snapshot = createSnapshot(state);
  snapshot.pendingCapture = true;
  undoStack.push(snapshot);

  if (undoStack.length > MAX_HISTORY_ENTRIES) {
    undoStack.shift();
  }

  // Any new user action invalidates the redo branch.
  redoStack.length = 0;

  updateHistoryUI();
}

// Finalizes the most recent recordSnapshot() entry after the synchronous mutation completes.
export function finalizePendingSnapshot(state) {
  if (undoStack.length === 0 || !state) return;

  const top = undoStack[undoStack.length - 1];
  if (!top || !top.pendingCapture) return;

  top.pendingCapture = false;
  const { touchedIds, orderChanged } = computeElementDiff(top.elements, state.elements);
  top.touchedIds = touchedIds;
  top.orderChanged = orderChanged;
}

// Pushes a pre-captured snapshot onto the undo stack (used after pointer gestures).
export function pushUndoSnapshot(snapshot, afterState = null) {
  if (!snapshot) {
    return;
  }

  if (afterState && Array.isArray(afterState.elements)) {
    const { touchedIds, orderChanged } = computeElementDiff(snapshot.elements, afterState.elements);
    snapshot.touchedIds = touchedIds;
    snapshot.orderChanged = orderChanged;
    snapshot.pendingCapture = false;
  }

  undoStack.push(snapshot);

  if (undoStack.length > MAX_HISTORY_ENTRIES) {
    undoStack.shift();
  }

  redoStack.length = 0;
  updateHistoryUI();
}

// Peeks at the top undo snapshot without removing it.
export function peekUndoSnapshot() {
  return undoStack.length > 0 ? undoStack[undoStack.length - 1] : null;
}

// Peeks at the top redo snapshot without removing it.
export function peekRedoSnapshot() {
  return redoStack.length > 0 ? redoStack[redoStack.length - 1] : null;
}

// Returns the list of element IDs affected when transitioning from currentElements to targetSnapshot.
export function getAffectedElementIds(currentElements, targetSnapshot) {
  if (!targetSnapshot) {
    return [];
  }

  if (targetSnapshot.touchedIds instanceof Set) {
    return Array.from(targetSnapshot.touchedIds);
  }

  const { touchedIds } = computeElementDiff(currentElements, targetSnapshot.elements);
  return Array.from(touchedIds);
}

// Merges a snapshot onto currentState while preserving unrelated remote edits.
function applySnapshotToState(currentState, snapshot) {
  if (!(snapshot.touchedIds instanceof Set)) {
    currentState.elements = cloneElements(snapshot.elements);
    currentState.selectedElementIds = { ...snapshot.selectedElementIds };
    return;
  }

  const touched = snapshot.touchedIds;
  const snapshotMap = new Map(
    snapshot.elements.filter(el => el && el.id).map(el => [el.id, el])
  );
  const currentMap = new Map(
    currentState.elements.filter(el => el && el.id).map(el => [el.id, el])
  );

  const nextElements = [];

  // 1. Walk the snapshot in order:
  //    - Touched elements are restored/reverted from snapshot.
  //    - Untouched elements keep their latest state from currentMap (preserving remote updates,
  //      and respecting remote deletions if absent from currentMap).
  for (const snapEl of snapshot.elements) {
    if (!snapEl || !snapEl.id) continue;

    if (touched.has(snapEl.id)) {
      nextElements.push(cloneElement(snapEl));
    } else if (currentMap.has(snapEl.id)) {
      nextElements.push(currentMap.get(snapEl.id));
    }
  }

  // 2. Keep any unrelated elements created remotely after the snapshot was captured.
  for (const curEl of currentState.elements) {
    if (!curEl || !curEl.id) continue;
    if (!snapshotMap.has(curEl.id) && !touched.has(curEl.id)) {
      nextElements.push(curEl);
    }
  }

  const nextIds = new Set(nextElements.filter(el => !el.isDeleted).map(el => el.id));
  const nextSelection = {};
  for (const id of Object.keys(snapshot.selectedElementIds || {})) {
    if (nextIds.has(id)) {
      nextSelection[id] = true;
    }
  }

  currentState.elements = nextElements;
  currentState.selectedElementIds = nextSelection;
}

// Rolls back to the previous state snapshot in the undo stack.
export function undo(state, notify) {
  if (undoStack.length === 0) {
    return false;
  }

  const snapshot = undoStack.pop();

  // 1. Save current state to the redo stack preserving the same touched scope
  const redoEntry = createSnapshot(state);
  if (snapshot.touchedIds instanceof Set) {
    redoEntry.touchedIds = new Set(snapshot.touchedIds);
    redoEntry.orderChanged = Boolean(snapshot.orderChanged);
  }
  redoStack.push(redoEntry);

  // 2. Restore previous state from undo stack
  applySnapshotToState(state, snapshot);

  updateHistoryUI();
  if (typeof notify === 'function') {
    notify();
  }
  return true;
}

// Replays the next state snapshot in the redo stack.
export function redo(state, notify) {
  if (redoStack.length === 0) {
    return false;
  }

  const snapshot = redoStack.pop();

  // 1. Save current state to the undo stack preserving the same touched scope
  const undoEntry = createSnapshot(state);
  if (snapshot.touchedIds instanceof Set) {
    undoEntry.touchedIds = new Set(snapshot.touchedIds);
    undoEntry.orderChanged = Boolean(snapshot.orderChanged);
  }
  undoStack.push(undoEntry);

  // 2. Restore next state from redo stack
  applySnapshotToState(state, snapshot);

  updateHistoryUI();
  if (typeof notify === 'function') {
    notify();
  }
  return true;
}

// Returns whether an undo action is currently available.
export function canUndo() {
  return undoStack.length > 0;
}

// Returns whether a redo action is currently available.
export function canRedo() {
  return redoStack.length > 0;
}

// Clears all history entries (used when resetting scene).
export function clearHistory() {
  undoStack.length = 0;
  redoStack.length = 0;
  updateHistoryUI();
}

// Updates enabled/disabled state of Undo and Redo UI buttons.
export function updateHistoryUI() {
  const undoBtn = document.getElementById('btn-undo');
  const redoBtn = document.getElementById('btn-redo');

  if (undoBtn) {
    undoBtn.disabled = !canUndo();
    undoBtn.style.opacity = canUndo() ? '1' : '0.35';
    undoBtn.style.pointerEvents = canUndo() ? 'auto' : 'none';
  }

  if (redoBtn) {
    redoBtn.disabled = !canRedo();
    redoBtn.style.opacity = canRedo() ? '1' : '0.35';
    redoBtn.style.pointerEvents = canRedo() ? 'auto' : 'none';
  }
}
