// ============================================================================
// Main Application Entry Point
// Connects shared state, coordinates, event delegation, and the two renderers.
// ============================================================================

import { setupCanvases, resizeCanvases, canvasElements } from './core/viewport.js';
import {
  getState,
  subscribe,
  addElement,
  updateElement,
  updateElements,
  setDraftElement,
  clearDraftElement,
  setSelectedElementIds,
  toggleElementSelection,
  createSnapshot,
  pushUndoSnapshot,
  peekUndoSnapshot,
  peekRedoSnapshot,
  getAffectedElementIds,
  registerHistoryActionHandler,
  registerDeleteActionHandler,
  setReadOnlyMode,
  clearHistory,
  notify
} from './core/state.js';
import { createElement, createDraftElement, normalizeElementBounds } from './core/element-factory.js';
import {
    screenToScene,
    sceneToScreen
} from './core/coordinates.js';
import { renderStaticScene } from './core/static-renderer.js';
import {
    renderInteractiveScene,
    remoteSelections
} from './core/interactive-renderer.js';

import { loadComponent } from './component-loader.js';
import { initToolbarUI } from './features/ui/toolbar.js';
import { initPropertiesPanel } from './features/ui/properties-panel.js';
import { initKeyboardShortcuts } from './features/tools/keyboard-shortcuts.js';
import { onShapeCommitted, updateCanvasCursor } from './features/tools/tool-manager.js';
import { createPencilStroke, addPencilPoint } from './features/drawing/pencil.js';
import { normalizeFreehandElement } from './features/drawing/freehand.js';
import { measureText } from './features/drawing/text.js';
import { startTextEditor, commitTextEditor, cancelTextEditor, isEditingText } from './features/ui/text-editor.js';
import { hitTestElements, hitTestElementsIncludingLocked, doesElementIntersectBox } from './features/selection/hit-test.js';
import { hitTestTransformHandles, resizeElement, hitTestLineEndpointHandles, hitTestLineMidpointHandles, hitTestLineIntermediateHandles } from './features/selection/transform.js';
import { initZoomControls } from './features/ui/zoom-controls.js';
import { zoomAtPointer, panByScreenDelta } from './features/viewport/zoom-pan.js';
import { initContextMenu, showContextMenu, hideContextMenu } from './features/ui/context-menu.js';
import { snapToGrid, snapPointToGrid, getActiveSnapStep } from './features/grid/grid-snapping.js';
import { initTopbar } from './features/ui/topbar.js';
import { initTheme } from './features/ui/topbar.js';
import { initExportDialog } from './features/ui/export-dialog.js';
import { initDragAndDrop, loadFromJsonString } from './features/export/export-json.js';
import {
  loadFromLocalStorage,
  debouncedSaveToLocalStorage,
  saveToLocalStorage
} from './features/storage/local-storage.js';
import { initStatusBar } from './features/ui/status-bar.js';
import { computeSnaps } from './features/selection/snap-engine.js';
import { setSnapGuides, clearSnapGuides } from './features/selection/snap-overlay.js';
import { initFloatingToolbar } from './features/ui/floating-toolbar.js';
import { initLayersPanel } from './features/ui/layers-panel.js';
import {
    applyRoomMembershipEvent,
    handleRoomAccessRevoked,
    initCollaborationAccess,
    refreshCurrentRoomDetails,
    showAuthModal
} from './features/ui/collab-auth-ui.js';
import { waitForAuthReady } from './features/api/auth-api.js';

import {
    connectDrawingRoom,
    isCollaborationConnected,
    setCollaborationCanEdit,
    sendDrawingDelta,
    sendCursorUpdate,
    sendSelectionUpdate,
    disconnectDrawingRoom,
    requestElementLock,
    releaseElementLock
} from './features/api/drawing-sync.js';

// Interaction tracking variables for drawing, moving elements, marquee selection, resizing, and panning.
let isDrawing = false;
let currentUserName = "Guest";
let pendingTextEditElementId = null;
let isDraggingElements = false;
let hasSentEditingStart = false;
let isMarqueeSelecting = false;
let isResizing = false;
let isPanning = false;
let isSpacePressed = false;
let panStartScreen = { x: 0, y: 0 };
let activeResizeHandle = null;
let resizingElementId = null;
let initialResizeBounds = null;
let startScenePos = { x: 0, y: 0 };
let currentDraft = null;
let dragInitialPositions = {};
let cursorId = crypto.randomUUID();
// Stores collaborative locks received from the backend.
const collaborativeLocks = new Map();

// Tracks expiration timers for unused lock reservations.
const lockReservationTimers = new Map();

// Tracks lock requests awaiting backend approval.
const pendingLockRequests = new Set();

// Tracks locks that must be released if approval arrives after pointer-up.
const releaseAfterGrant = new Set();

// Tracks lock requests initiated during the current pointer gesture.
const pendingLockGestureIds = new Set();

// Tracks locks acquired for the current editing gesture.
const activeGestureLockIds = new Set();

// Prevents repeated requests after a lock has been denied.
const deniedLockRequests = new Set();

// Tracks per-element deferred unlock timers so new gestures/undos can cancel pending releases.
const deferredReleaseTimers = new Map();

// Tracks elements whose /unlock was sent and is awaiting server UNLOCKED confirmation.
const releasingLocks = new Set();

// Tracks an in-flight collaborative Undo/Redo waiting for lock ownership.
let pendingHistoryOperation = null;

// Tracks an in-flight collaborative element deletion waiting for lock ownership.
let pendingDeleteOperation = null;

let lastDragMoveLogAt = 0;

// Logs throttled position updates during an active drag gesture so console output stays readable.
function logDragPositionUpdate(elementId, coords) {
    const now = Date.now();
    if (now - lastDragMoveLogAt >= 150) {
        lastDragMoveLogAt = now;
        console.log("[DRAG DEBUG] Position updated", {
            elementId,
            x: coords?.x,
            y: coords?.y
        });
    }
}

// Tracks an in-flight pointer gesture (drag, resize, endpoint, bend-point) waiting for lock ownership.
let pendingPointerGesture = null;

// Floating toast banner timer for collaboration lock conflicts.
let noticeTimer = null;

function showCollaborationNotice(message) {
    if (!message || typeof document === 'undefined') return;

    let banner = document.getElementById('collab-notice-toast');
    if (!banner) {
        banner = document.createElement('div');
        banner.id = 'collab-notice-toast';
        banner.setAttribute('role', 'status');
        banner.setAttribute('aria-live', 'polite');
        Object.assign(banner.style, {
            position: 'fixed',
            top: '72px',
            left: '50%',
            transform: 'translateX(-50%)',
            zIndex: '2000',
            padding: '8px 16px',
            borderRadius: '8px',
            background: '#2c2b28',
            color: '#f7f5f0',
            fontSize: '13px',
            fontWeight: '500',
            boxShadow: '0 6px 20px rgba(0, 0, 0, 0.25)',
            border: '1px solid rgba(255, 255, 255, 0.12)',
            pointerEvents: 'none',
            transition: 'opacity 0.2s ease',
            opacity: '0'
        });
        document.body.appendChild(banner);
    }

    banner.textContent = message;
    banner.style.opacity = '1';

    if (noticeTimer) {
        clearTimeout(noticeTimer);
    }
    noticeTimer = setTimeout(() => {
        banner.style.opacity = '0';
        noticeTimer = null;
    }, 3500);
}


// Drawing synchronization queue.
let syncTimer = null;
let lastDrawingDeltaSentAt = 0;

const pendingUpserts = new Map();

const pendingDeletions = new Map();


// Immediately send all pending drawing changes. Returns true if a delta was sent.
function flushPendingDrawingChanges() {

    // Cancel the scheduled batch timer.
    if (syncTimer !== null) {
        clearTimeout(syncTimer);
        syncTimer = null;
    }

    // Collect pending changes.
    const upserts = Array.from(pendingUpserts.values());
    const deletions = Object.fromEntries(pendingDeletions);

    // Clear the queues.
    pendingUpserts.clear();
    pendingDeletions.clear();

    // Send changes immediately.
    if (upserts.length > 0 || Object.keys(deletions).length > 0) {
        lastDrawingDeltaSentAt = Date.now();
        sendDrawingDelta(
            currentUserName,
            upserts,
            deletions
        );

        return true;
    }

    return false;
}

// Endpoint drag state (for arrow/line head/tail independent dragging)
let isDraggingEndpoint = false;
let endpointDragElementId = null;
let endpointDragHandle = null; // 'start' | 'end'
let endpointDragInitialPoints = null;
let endpointDragInitialOrigin = null;

// Bend-point drag state (for moving or inserting intermediate polyline points)
let isDraggingBendPoint = false;
let bendPointElementId = null;
let bendPointIndex = null;        // which points[] index is being dragged
let bendPointInitialPoints = null;
let bendPointInitialOrigin = null;

// History gesture snapshot tracking variables
let beforeGestureSnapshot = null;
let gestureHasMoved = false;

// Populates initial demonstration elements to verify the rendering pipeline.
function seedDemonstrationElements() {
  // 1. Title text element
  const titleText = 'Excalidraw Vanilla — Stage 19 Arrow Labels & Element Locking';
  const titleMeasured = measureText(titleText, 26, 1, 1.25);
  const title = createElement('text', {
    x: 60,
    y: 80,
    width: titleMeasured.width,
    height: titleMeasured.height,
    text: titleText,
    fontSize: 26,
    strokeColor: '#6965db'
  });

  // 2. Subtitle text element
  const subtitleText = 'Draw, edit, or move anything: your drawing is continuously auto-saved to browser storage and restored on refresh!';
  const subtitleMeasured = measureText(subtitleText, 15, 1, 1.25);
  const subtitle = createElement('text', {
    x: 60,
    y: 118,
    width: subtitleMeasured.width,
    height: subtitleMeasured.height,
    text: subtitleText,
    fontSize: 15,
    strokeColor: '#868e96'
  });

  // 3. Sample Rectangle (Layer 1 - Bottom)
  const rect = createElement('rectangle', {
    x: 60,
    y: 165,
    width: 160,
    height: 120,
    strokeColor: '#6965db',
    backgroundColor: '#ececfb',
    strokeWidth: 2
  });

  // 4. Sample Ellipse (Layer 2 - Middle - Overlaps Rectangle)
  const ellipse = createElement('ellipse', {
    x: 155,
    y: 195,
    width: 155,
    height: 120,
    strokeColor: '#2f9e44',
    backgroundColor: '#b2f2bb',
    strokeWidth: 2
  });

  // 5. Sample Diamond (Layer 3 - Top - Overlaps Ellipse)
  const diamond = createElement('diamond', {
    x: 255,
    y: 165,
    width: 145,
    height: 130,
    strokeColor: '#f08c00',
    backgroundColor: '#ffec99',
    strokeWidth: 2
  });

  // 6. Sample Line
  const line = createElement('line', {
    x: 510,
    y: 175,
    width: 110,
    height: 80,
    points: [[0, 0], [110, 80]],
    strokeColor: '#1971c2',
    strokeWidth: 2
  });

  // 7. Sample Arrow
  const arrow = createElement('arrow', {
    x: 640,
    y: 175,
    width: 110,
    height: 80,
    points: [[0, 0], [110, 80]],
    strokeColor: '#f08c00',
    strokeWidth: 2
  });

  // 8. Sample Freehand Stroke
  const freehandSample = createElement('freedraw', {
    x: 780,
    y: 175,
    width: 110,
    height: 80,
    points: [
      [0, 50], [15, 65], [35, 75], [55, 45], [75, 20], [95, 10], [110, 25]
    ],
    strokeColor: '#7950f2',
    strokeWidth: 3
  });

  // 9. Sample Multiline Editable Text
  const multilineText = '• Double-click me to edit!\n• Press Ctrl+Enter or click away to save\n• Press Escape to cancel';
  const multilineMeasured = measureText(multilineText, 20, 1, 1.3);
  const multilineSample = createElement('text', {
    x: 60,
    y: 295,
    width: multilineMeasured.width,
    height: multilineMeasured.height,
    text: multilineText,
    fontSize: 20,
    fontFamily: 1,
    lineHeight: 1.3,
    strokeColor: '#e03131'
  });

  // Add initial shapes to the committed collection.
  addElement(title);
  addElement(subtitle);
  addElement(rect);
  addElement(ellipse);
  addElement(diamond);
  addElement(line);
  addElement(arrow);
  addElement(freehandSample);
  addElement(multilineSample);

  // Keep initial selection empty so the Properties Panel does not cover seeded demo shapes on boot.
  setSelectedElementIds([]);

  // Clear history so the initial seeded demonstration is not treated as undoable actions
  clearHistory();
}

// Sends an unlock request and marks the element as releasing until UNLOCKED returns.
function releaseLockWithTracking(elementId) {
    const lock = collaborativeLocks.get(elementId);
    if (lock && lock.clientId === cursorId) {
        releasingLocks.add(elementId);
        const sent = releaseElementLock(elementId);
        if (!sent) {
            releasingLocks.delete(elementId);
            return;
        }
        // Failsafe: never leave releasingLocks wedged if an UNLOCKED ack is missed during disconnect.
        setTimeout(() => {
            releasingLocks.delete(elementId);
        }, 2500);
    }
}

// Checks whether the current browser owns all required element locks.
function ensureCollaborativeLocks(elementIds) {

    // If not connected to a collaboration backend, allow local single-user interactions.
    if (!isCollaborationConnected()) {
        return true;
    }

    const uniqueIds = [...new Set(elementIds.filter(Boolean))];

    let allLocksOwned = true;

    for (const elementId of uniqueIds) {

        // Cancel any pending deferred unlock for this element since a new gesture needs it.
        const deferredTimer = deferredReleaseTimers.get(elementId);
        if (deferredTimer) {
            clearTimeout(deferredTimer);
            deferredReleaseTimers.delete(elementId);
        }

        // Wait for an in-flight /unlock to complete before re-acquiring.
        if (releasingLocks.has(elementId)) {
            allLocksOwned = false;
            continue;
        }

        const lock = collaborativeLocks.get(elementId);

        // This browser already owns the lock.
        if (lock && lock.clientId === cursorId) {

            // Cancel the unused-lock reservation timer.
            const timerId = lockReservationTimers.get(elementId);

            if (timerId) {
                clearTimeout(timerId);
                lockReservationTimers.delete(elementId);
            }

            continue;
        }

        // Another collaborator owns this lock.
        if (lock) {
            allLocksOwned = false;
            continue;
        }

        allLocksOwned = false;

        // If a lock request is already in flight, re-claim it for this gesture instead of auto-releasing.
        if (pendingLockRequests.has(elementId)) {
            releaseAfterGrant.delete(elementId);
            pendingLockGestureIds.add(elementId);
            continue;
        }

        // Don't repeat requests that were already denied.
        if (deniedLockRequests.has(elementId)) {
            continue;
        }

        // Track the request.
        pendingLockRequests.add(elementId);
        pendingLockGestureIds.add(elementId);

        // Request ownership from the backend.
        const sent = requestElementLock(
            elementId,
            currentUserName,
            cursorId
        );

        // Allow another attempt if sending failed.
        if (!sent) {
            pendingLockRequests.delete(elementId);
            pendingLockGestureIds.delete(elementId);
            console.error("[Lock] Failed to send collaborative lock request:", elementId);
        }
    }

    // Register locks for the gesture only when ALL requested
    // elements are already owned by this browser.
    if (allLocksOwned) {
        uniqueIds.forEach(elementId => {
            activeGestureLockIds.add(elementId);
        });
    }

    return allLocksOwned;
}

// Finish the current collaborative lock gesture.
function finishCollaborativeLockGesture() {

    // Send all final drawing changes before releasing locks.
    const sentDelta = flushPendingDrawingChanges();

    // Snapshot locks to release
    const idsToRelease = [...activeGestureLockIds];
    activeGestureLockIds.clear();

    const pendingToRelease = [...pendingLockGestureIds];
    pendingLockGestureIds.clear();

    // Ensure /unlock never races an in-flight /drawing-delta flushed either just now or via syncTimer.
    const elapsedSinceDelta = Date.now() - lastDrawingDeltaSentAt;
    const minReleaseDelay = sentDelta ? 250 : (elapsedSinceDelta < 250 ? 250 - elapsedSinceDelta : 0);
    const releaseDelayMs = Math.max(0, minReleaseDelay);

    const releaseNowOrLater = (elementId, isPending) => {
        const existingDeferred = deferredReleaseTimers.get(elementId);
        if (existingDeferred) {
            clearTimeout(existingDeferred);
        }

        const executeRelease = () => {
            deferredReleaseTimers.delete(elementId);

            // Never release if another active gesture or pending operation claimed this lock.
            if (
                activeGestureLockIds.has(elementId) ||
                pendingLockGestureIds.has(elementId) ||
                pendingTextEditElementId === elementId ||
                (pendingPointerGesture && pendingPointerGesture.elementIds.includes(elementId)) ||
                (pendingHistoryOperation && pendingHistoryOperation.affectedIds.includes(elementId)) ||
                (pendingDeleteOperation && pendingDeleteOperation.selectedIds.includes(elementId))
            ) {
                return;
            }

            const lock = collaborativeLocks.get(elementId);
            if (lock && lock.clientId === cursorId) {
                releaseLockWithTracking(elementId);
            } else if (isPending && pendingLockRequests.has(elementId)) {
                releaseAfterGrant.add(elementId);
            }
        };

        if (releaseDelayMs === 0) {
            executeRelease();
        } else {
            const timerId = setTimeout(executeRelease, releaseDelayMs);
            deferredReleaseTimers.set(elementId, timerId);
        }
    };

    for (const elementId of idsToRelease) {
        releaseNowOrLater(elementId, false);
    }

    for (const elementId of pendingToRelease) {
        releaseNowOrLater(elementId, true);
    }
}

// Executes a local state mutation while owning all required collaborative locks, then flushes & unlocks.
function executeWithOwnedLocks(elementIds, executeFn) {
    for (const elementId of elementIds) {
        const resTimer = lockReservationTimers.get(elementId);
        if (resTimer) {
            clearTimeout(resTimer);
            lockReservationTimers.delete(elementId);
        }
        const defTimer = deferredReleaseTimers.get(elementId);
        if (defTimer) {
            clearTimeout(defTimer);
            deferredReleaseTimers.delete(elementId);
        }
        pendingLockGestureIds.delete(elementId);
        activeGestureLockIds.add(elementId);
    }

    const result = executeFn();

    // Flush drawing delta immediately and schedule lock release after DB transaction completes.
    finishCollaborativeLockGesture();

    return result;
}

// Releases any locks requested/acquired for an aborted pending operation and notifies the user.
function releaseAbortedPendingLocks(elementIds, noticeMessage = null) {
    for (const elementId of elementIds) {
        if (pendingLockGestureIds.has(elementId)) {
            const lock = collaborativeLocks.get(elementId);
            if (lock && lock.clientId === cursorId) {
                activeGestureLockIds.add(elementId);
            }
        }
    }
    finishCollaborativeLockGesture();

    if (noticeMessage) {
        showCollaborationNotice(noticeMessage);
    }
}

// Aborts an in-flight Undo/Redo lock request without altering history stacks or canvas state.
function abortPendingHistoryOperation(noticeMessage = null) {
    if (!pendingHistoryOperation) {
        return;
    }

    const op = pendingHistoryOperation;
    pendingHistoryOperation = null;

    if (op.timeoutId) {
        clearTimeout(op.timeoutId);
    }

    releaseAbortedPendingLocks(op.affectedIds, noticeMessage);
}

function resetCollaborationLockState() {
    if (pendingPointerGesture?.timeoutId) {
        clearTimeout(pendingPointerGesture.timeoutId);
    }
    pendingPointerGesture = null;
    if (pendingHistoryOperation?.timeoutId) {
        clearTimeout(pendingHistoryOperation.timeoutId);
    }
    pendingHistoryOperation = null;
    if (pendingDeleteOperation?.timeoutId) {
        clearTimeout(pendingDeleteOperation.timeoutId);
    }
    pendingDeleteOperation = null;
    pendingTextEditElementId = null;

    lockReservationTimers.forEach(timerId => clearTimeout(timerId));
    lockReservationTimers.clear();
    deferredReleaseTimers.forEach(timerId => clearTimeout(timerId));
    deferredReleaseTimers.clear();

    collaborativeLocks.clear();
    pendingLockRequests.clear();
    deniedLockRequests.clear();
    releaseAfterGrant.clear();
    pendingLockGestureIds.clear();
    activeGestureLockIds.clear();
    releasingLocks.clear();
}

// Aborts an in-flight Delete lock request without deleting elements or creating history entries.
function abortPendingDeleteOperation(noticeMessage = null) {
    if (!pendingDeleteOperation) {
        return;
    }

    const op = pendingDeleteOperation;
    pendingDeleteOperation = null;

    if (op.timeoutId) {
        clearTimeout(op.timeoutId);
    }

    releaseAbortedPendingLocks(op.selectedIds, noticeMessage);
}

// Aborts an in-flight pointer gesture waiting on collaborative locks without mutating state.
function abortPendingPointerGesture(noticeMessage = null) {
    if (!pendingPointerGesture) {
        return;
    }

    const op = pendingPointerGesture;
    pendingPointerGesture = null;

    if (op.timeoutId) {
        clearTimeout(op.timeoutId);
    }

    if (typeof op.onAbort === 'function') {
        op.onAbort();
    }

    releaseAbortedPendingLocks(op.elementIds, noticeMessage);
}

// Claims lock timers for elementIds when all locks are owned by this browser and activates the gesture.
function activateLockOwnedIds(elementIds) {
    for (const elementId of elementIds) {
        const resTimer = lockReservationTimers.get(elementId);
        if (resTimer) {
            clearTimeout(resTimer);
            lockReservationTimers.delete(elementId);
        }
        const defTimer = deferredReleaseTimers.get(elementId);
        if (defTimer) {
            clearTimeout(defTimer);
            deferredReleaseTimers.delete(elementId);
        }
        pendingLockGestureIds.delete(elementId);
        activeGestureLockIds.add(elementId);
    }
}

// Starts a lock-protected pointer gesture immediately or queues it until backend grants the lock.
function tryBeginLockProtectedGesture(config) {
    const {
        elementIds,
        actionLabel = 'edit',
        startPos,
        onActivate,
        onApplyMove,
        onComplete,
        onAbort
    } = config;

    if (pendingPointerGesture) {
        abortPendingPointerGesture();
    }

    // Clear stale denied entries if no remote lock currently exists so transient denials never wedge dragging.
    for (const id of elementIds) {
        if (deniedLockRequests.has(id) && !collaborativeLocks.get(id)) {
            deniedLockRequests.delete(id);
        }
    }

    if (ensureCollaborativeLocks(elementIds)) {
        console.log("[DRAG DEBUG] Lock ready (immediate)", {
            elementIds,
            actionLabel
        });
        onActivate();
        return true;
    }

    const conflictMessage = findLockConflictMessage(elementIds, actionLabel);
    if (conflictMessage) {
        console.warn("[DRAG DEBUG] Gesture blocked by lock conflict", {
            elementIds,
            actionLabel,
            conflictMessage
        });
        showCollaborationNotice(conflictMessage);
        if (typeof onAbort === 'function') {
            onAbort();
        }
        return false;
    }

    console.log("[DRAG DEBUG] Lock requested (waiting for backend)", {
        elementIds,
        actionLabel
    });

    pendingPointerGesture = {
        elementIds: [...new Set(elementIds.filter(Boolean))],
        actionLabel,
        startScenePos: { ...startPos },
        latestScenePos: { ...startPos },
        lastEventMeta: { ctrlKey: false, shiftKey: false },
        completed: false,
        onActivate,
        onApplyMove,
        onComplete,
        onAbort,
        timeoutId: setTimeout(() => {
            if (pendingPointerGesture) {
                console.error('[Lock] Timed out waiting for collaborative lock:', elementIds);
                abortPendingPointerGesture(`Cannot ${actionLabel}: timed out waiting for collaborative lock.`);
            }
        }, 3000)
    };

    return false;
}

// Checks whether any element in elementIds is already locked by another collaborator or denied.
function findLockConflictMessage(elementIds, actionLabel) {
    for (const elementId of elementIds) {
        const lock = collaborativeLocks.get(elementId);
        if (lock && lock.clientId !== cursorId) {
            return `Cannot ${actionLabel}: ${lock.username || 'another collaborator'} is currently editing an affected element.`;
        }
        if (deniedLockRequests.has(elementId)) {
            return `Cannot ${actionLabel}: another collaborator currently owns an affected element.`;
        }
    }
    return null;
}

// Lock-aware wrapper around Undo and Redo for collaborative rooms.
function handleCollaborativeHistoryAction(action, executeLocalHistory) {
    if (isEditingText()) {
        return false;
    }

    const state = getState();
    const targetSnapshot = action === 'undo' ? peekUndoSnapshot() : peekRedoSnapshot();
    if (!targetSnapshot) {
        return false;
    }

    const affectedIds = getAffectedElementIds(state.elements, targetSnapshot);

    // Single-user mode or pure layer-order changes execute immediately.
    if (!isCollaborationConnected() || affectedIds.length === 0) {
        return executeLocalHistory();
    }

    if (pendingHistoryOperation || pendingDeleteOperation) {
        console.warn(`[History] ${action} ignored while a previous lock request is pending.`);
        return false;
    }

    const conflictMessage = findLockConflictMessage(affectedIds, action === 'undo' ? 'undo' : 'redo');
    if (conflictMessage) {
        showCollaborationNotice(conflictMessage);
        console.warn(`[History] ${action} blocked:`, conflictMessage);
        return false;
    }

    if (ensureCollaborativeLocks(affectedIds)) {
        return executeWithOwnedLocks(affectedIds, executeLocalHistory);
    }

    pendingHistoryOperation = {
        action,
        affectedIds,
        executeLocalHistory,
        timeoutId: setTimeout(() => {
            if (pendingHistoryOperation) {
                console.warn(`[History] Timed out waiting for locks before ${action}`);
                abortPendingHistoryOperation(`Cannot ${action}: timed out waiting for collaborative lock.`);
            }
        }, 5000)
    };

    return true;
}

// Lock-aware wrapper around element deletion for collaborative rooms.
function handleCollaborativeDeleteAction(selectedIds, executeLocalDelete) {
    if (isEditingText()) {
        return false;
    }

    const uniqueIds = [...new Set(selectedIds.filter(Boolean))];
    if (uniqueIds.length === 0) {
        return false;
    }

    // Single-user mode deletes immediately without lock requests.
    if (!isCollaborationConnected()) {
        return executeLocalDelete(uniqueIds);
    }

    if (pendingDeleteOperation || pendingHistoryOperation) {
        console.warn("[Delete] Delete ignored while a previous lock request is pending.");
        return false;
    }

    const conflictMessage = findLockConflictMessage(uniqueIds, 'delete');
    if (conflictMessage) {
        showCollaborationNotice(conflictMessage);
        console.warn("[Delete] Blocked due to lock conflict:", conflictMessage);
        return false;
    }

    if (ensureCollaborativeLocks(uniqueIds)) {
        return executeWithOwnedLocks(uniqueIds, () => executeLocalDelete(uniqueIds));
    }

    pendingDeleteOperation = {
        selectedIds: uniqueIds,
        executeLocalDelete,
        timeoutId: setTimeout(() => {
            if (pendingDeleteOperation) {
                console.warn("[Delete] Timed out waiting for collaborative locks");
                abortPendingDeleteOperation("Cannot delete: timed out waiting for collaborative lock.");
            }
        }, 5000)
    };

    return true;
}
// Handles pointerdown: starts drawing, moving elements, marquee box selection, or canvas panning.
function handlePointerDown(event) {
  // Allow primary (left) mouse clicks and middle mouse wheel button (for panning).
  if (event.button !== 0 && event.button !== 1) {
    return;
  }

  // Prevent native browser drag-and-drop and text selection from intercepting pointer events
  event.preventDefault();

  // If the user is currently typing in the text editor, let the editor handle blur/clicks.
  if (isEditingText()) {
    console.log("[DRAG DEBUG] Pointer down ignored (inline text editor active)");
    return;
  }

  // Cancel any lingering pending text edit, pointer gesture, history, or delete lock request if pointerdown begins elsewhere.
  pendingTextEditElementId = null;
  if (pendingPointerGesture) {
    abortPendingPointerGesture();
  }
  if (pendingHistoryOperation) {
    abortPendingHistoryOperation();
  }
  if (pendingDeleteOperation) {
    abortPendingDeleteOperation();
  }

  // Failsafe: force cleanup of any previous interaction state so interactions never stick
  if (isResizing) {
    isResizing = false;
    activeResizeHandle = null;
    resizingElementId = null;
    initialResizeBounds = null;
  }
  if (isDraggingElements) {
    isDraggingElements = false;
    dragInitialPositions = {};
  }
  if (isMarqueeSelecting) {
    isMarqueeSelecting = false;
    clearDraftElement();
  }

  // Reset history gesture tracking for new interaction
  beforeGestureSnapshot = null;
  gestureHasMoved = false;

  const container = canvasElements.container;
  // Capture pointer on container so release events are guaranteed to fire even if mouse leaves window
  if (container && container.setPointerCapture && event.pointerId !== undefined) {
    try {
      container.setPointerCapture(event.pointerId);
    } catch (err) {}
  }

  const state = getState();
  const activeToolType = state.activeTool.type;

  // 0. Canvas Viewport Panning (Hand tool, Spacebar held, or Middle mouse click)
  if (event.button === 1 || activeToolType === 'hand' || isSpacePressed) {
    isPanning = true;
    panStartScreen = { x: event.clientX, y: event.clientY };
    if (container) {
      container.style.cursor = 'grabbing';
    }
    return;
  }

  const containerRect = container.getBoundingClientRect();
  const scenePos = screenToScene(event.clientX, event.clientY, state.viewport, containerRect);
  console.log("[DRAG DEBUG] Pointer down", {
    pointerId: event.pointerId,
    button: event.button,
    activeTool: activeToolType,
    coordinates: { x: Math.round(scenePos.x * 100) / 100, y: Math.round(scenePos.y * 100) / 100 },
    zoom: state.viewport.zoom
  });

  // 1. Text Tool: spawn inline textarea editor at clicked location
  if (activeToolType === 'text') {
    if (state.isReadOnly) {
      return;
    }
    startTextEditor({ sceneX: scenePos.x, sceneY: scenePos.y });
    return;
  }

  // 2. Selection Tool: click handle to resize, click element to select/drag, or click empty canvas for marquee box
  if (activeToolType === 'selection') {
    const selectedIds = Object.keys(state.selectedElementIds);
    const hitElement = hitTestElements(scenePos.x, scenePos.y, state.elements, state.viewport.zoom);

    if (state.isReadOnly) {
      if (hitElement) {
        if (event.shiftKey) {
          toggleElementSelection(hitElement.id);
        } else if (!state.selectedElementIds[hitElement.id]) {
          setSelectedElementIds([hitElement.id]);
        }
        return;
      }
      if (!event.shiftKey) {
        setSelectedElementIds([]);
      }
      isMarqueeSelecting = true;
      startScenePos = scenePos;
      currentDraft = {
        type: 'selection',
        x: scenePos.x,
        y: scenePos.y,
        width: 0,
        height: 0
      };
      setDraftElement(currentDraft);
      return;
    }

    // 2a. Check if clicking on an active transform handle of a single selected element.
    // Skip handle capture during Shift+Click (multi-select) or when a higher z-order shape covers the pointer.
    if (selectedIds.length === 1 && !event.shiftKey) {
      const selectedEl = state.elements.find(el => el.id === selectedIds[0]);
      const hasHigherZOrderHit = Boolean(
        selectedEl &&
        hitElement &&
        hitElement.id !== selectedEl.id &&
        state.elements.indexOf(hitElement) > state.elements.indexOf(selectedEl)
      );
      if (selectedEl && !hasHigherZOrderHit) {
        // 2a-i. For lines/arrows: check endpoint handles first
        if (selectedEl.type === 'line' || selectedEl.type === 'arrow') {
          // Priority 1: existing intermediate (bend) point handles
          const intHit = hitTestLineIntermediateHandles(scenePos.x, scenePos.y, selectedEl, state.viewport.zoom);
          if (intHit) {
            console.log("[DRAG DEBUG] Line bend-point handle hit", { elementId: selectedEl.id, pointIndex: intHit.pointIndex });
            beginLockAwareBendPointDrag(selectedEl, intHit.pointIndex, scenePos, state);
            return;
          }

          // Priority 2: endpoint handles (start / end)
          const epHit = hitTestLineEndpointHandles(scenePos.x, scenePos.y, selectedEl, state.viewport.zoom);
          if (epHit) {
            console.log("[DRAG DEBUG] Line endpoint handle hit", { elementId: selectedEl.id, endpoint: epHit });
            beginLockAwareEndpointDrag(selectedEl, epHit, scenePos, state);
            return;
          }

          // Priority 3: segment midpoint handles — insert a new bend point then drag it
          // Preserve direct body dragging when a midpoint label is present.
          const hasLabel = Boolean(selectedEl.label && selectedEl.label.trim().length > 0);
          if (!hasLabel) {
            const midHit = hitTestLineMidpointHandles(scenePos.x, scenePos.y, selectedEl, state.viewport.zoom);
            if (midHit) {
              console.log("[DRAG DEBUG] Line midpoint handle hit", { elementId: selectedEl.id, segmentIndex: midHit.segmentIndex });
              beginLockAwareInsertBendPointDrag(selectedEl, midHit.segmentIndex, scenePos, state);
              return;
            }
          }
        }

        // 2a-ii. Regular bounding-box handles (lines/arrows use dedicated endpoint & bend handles above)
        if (selectedEl.type !== 'line' && selectedEl.type !== 'arrow') {
          const handleHit = hitTestTransformHandles(scenePos.x, scenePos.y, selectedEl, state.viewport.zoom);
          if (handleHit) {
            console.log("[DRAG DEBUG] Resize handle hit on selected element", {
              elementId: selectedEl.id,
              handle: handleHit.handle
            });
            beginLockAwareResize(selectedEl, handleHit.handle, scenePos, false);
            return;
          }
        }
      }
    }

    // 2b. Check if clicking on any element to select or move
    console.log("[DRAG DEBUG] Hit test result", {
      elementId: hitElement ? hitElement.id : null,
      elementType: hitElement ? hitElement.type : null,
      isLocked: hitElement ? Boolean(hitElement.isLocked) : null
    });

    if (hitElement) {
      if (event.shiftKey) {
        // Shift+Click: toggle selection of the clicked element
        toggleElementSelection(hitElement.id);
      } else {
        // Regular Click: if the clicked element is not already selected, select only it
        if (!state.selectedElementIds[hitElement.id]) {
          setSelectedElementIds([hitElement.id]);
        }
      }

      // Initialize dragging for all currently selected elements
      const updatedState = getState();
      const initialPositions = {};
      for (const el of updatedState.elements) {
        if (updatedState.selectedElementIds[el.id]) {
          initialPositions[el.id] = { x: el.x, y: el.y };
        }
      }

      // Only begin dragging if at least one element is selected.
      const elementsToDrag = Object.keys(initialPositions);
      if (elementsToDrag.length > 0) {
        beginLockAwareElementDrag(elementsToDrag, initialPositions, scenePos, updatedState);
      }
      return;
    }

    // 2c. Check if clicking on a transform handle of ANY unselected element (e.g. corner handle just outside shape)
    for (let i = state.elements.length - 1; i >= 0; i--) {
      const el = state.elements[i];
      if (el.isLocked || el.isHidden || el.isDeleted || el.type === 'line' || el.type === 'arrow') continue;
      const handleHit = hitTestTransformHandles(scenePos.x, scenePos.y, el, state.viewport.zoom);
      if (handleHit) {
        beginLockAwareResize(el, handleHit.handle, scenePos, true);
        return;
      }
    }

    // 2d. Clicked completely empty canvas: clear selection (unless holding Shift) and start marquee
    if (!event.shiftKey) {
      setSelectedElementIds([]);
    }

    isMarqueeSelecting = true;
    startScenePos = scenePos;
    currentDraft = {
      type: 'selection',
      x: scenePos.x,
      y: scenePos.y,
      width: 0,
      height: 0
    };
    setDraftElement(currentDraft);
    return;
  }

  // 3. Freehand Pencil Drawing Tool
  if (activeToolType === 'freedraw') {
    if (state.isReadOnly) return;
    isDrawing = true;
    startScenePos = scenePos;
    currentDraft = createPencilStroke(scenePos.x, scenePos.y, {
      strokeColor: state.elementProperties.strokeColor,
      strokeWidth: state.elementProperties.strokeWidth,
      opacity: state.elementProperties.opacity
    });

    setSelectedElementIds([]);
    setDraftElement(currentDraft);
    return;
  }

  // 4. Basic Shape Drawing Tools
  const basicShapeTools = ['rectangle', 'ellipse', 'diamond', 'line', 'arrow'];
  if (state.isReadOnly || !basicShapeTools.includes(activeToolType)) {
    return;
  }

  isDrawing = true;
  const snapStep = getActiveSnapStep(event);
  startScenePos = snapPointToGrid(scenePos.x, scenePos.y, snapStep);

  // Create zero-dimension draft element at click location.
  currentDraft = createDraftElement(activeToolType, startScenePos.x, startScenePos.y, {
    strokeColor: state.elementProperties.strokeColor,
    backgroundColor: state.elementProperties.backgroundColor,
    fillStyle: state.elementProperties.fillStyle,
    strokeWidth: state.elementProperties.strokeWidth,
    strokeStyle: state.elementProperties.strokeStyle,
    roughness: state.elementProperties.roughness,
    opacity: state.elementProperties.opacity
  });

  setSelectedElementIds([]);
  setDraftElement(currentDraft);
}

// Helper: starts or queues bend-point dragging once the collaborative lock is owned.
function beginLockAwareBendPointDrag(el, pointIndex, scenePos, snapshotState) {
  const initialPoints = el.points.map(p => [...p]);
  const initialOrigin = { x: el.x, y: el.y };
  const snapBefore = createSnapshot(snapshotState);

  const activate = () => {
    isDraggingBendPoint = true;
    bendPointElementId = el.id;
    bendPointIndex = pointIndex;
    bendPointInitialPoints = initialPoints.map(p => [...p]);
    bendPointInitialOrigin = { ...initialOrigin };
    startScenePos = { ...scenePos };
    beforeGestureSnapshot = snapBefore;
  };

  tryBeginLockProtectedGesture({
    elementIds: [el.id],
    actionLabel: 'edit',
    startPos: scenePos,
    onActivate: activate,
    onApplyMove: (pos, meta) => applyBendPointDragAtScenePos(pos, meta),
    onComplete: (op) => {
      activate();
      applyBendPointDragAtScenePos(op.latestScenePos, op.lastEventMeta);
      finalizeBendPointDragGesture(canvasElements.container);
    }
  });
}

// Helper: starts or queues endpoint dragging once the collaborative lock is owned.
function beginLockAwareEndpointDrag(el, handle, scenePos, snapshotState) {
  const initialPoints = el.points.map(p => [...p]);
  const initialOrigin = { x: el.x, y: el.y };
  const snapBefore = createSnapshot(snapshotState);

  const activate = () => {
    isDraggingEndpoint = true;
    endpointDragElementId = el.id;
    endpointDragHandle = handle;
    endpointDragInitialPoints = initialPoints.map(p => [...p]);
    endpointDragInitialOrigin = { ...initialOrigin };
    startScenePos = { ...scenePos };
    beforeGestureSnapshot = snapBefore;
  };

  tryBeginLockProtectedGesture({
    elementIds: [el.id],
    actionLabel: 'edit',
    startPos: scenePos,
    onActivate: activate,
    onApplyMove: (pos, meta) => applyEndpointDragAtScenePos(pos, meta, getState()),
    onComplete: (op) => {
      activate();
      applyEndpointDragAtScenePos(op.latestScenePos, op.lastEventMeta, getState());
      finalizeEndpointDragGesture(canvasElements.container);
    }
  });
}

// Helper: inserts a midpoint bend point and starts/queues bend-point dragging under lock.
function beginLockAwareInsertBendPointDrag(el, segmentIndex, scenePos, snapshotState) {
  const snapBefore = createSnapshot(snapshotState);
  let inserted = false;

  const insertAndActivate = () => {
    if (!inserted) {
      inserted = true;
      const insertIdx = segmentIndex + 1;
      const newPx = Math.round(scenePos.x - el.x);
      const newPy = Math.round(scenePos.y - el.y);
      const newPoints = [
        ...el.points.slice(0, insertIdx).map(p => [...p]),
        [newPx, newPy],
        ...el.points.slice(insertIdx).map(p => [...p])
      ];
      updateElement(el.id, { points: newPoints });
      const updatedEl = getState().elements.find(e => e.id === el.id);
      isDraggingBendPoint = true;
      bendPointElementId = el.id;
      bendPointIndex = insertIdx;
      bendPointInitialPoints = newPoints.map(p => [...p]);
      bendPointInitialOrigin = { x: updatedEl ? updatedEl.x : el.x, y: updatedEl ? updatedEl.y : el.y };
      startScenePos = { ...scenePos };
      beforeGestureSnapshot = snapBefore;
    }
  };

  tryBeginLockProtectedGesture({
    elementIds: [el.id],
    actionLabel: 'edit',
    startPos: scenePos,
    onActivate: insertAndActivate,
    onApplyMove: (pos, meta) => applyBendPointDragAtScenePos(pos, meta),
    onComplete: (op) => {
      insertAndActivate();
      applyBendPointDragAtScenePos(op.latestScenePos, op.lastEventMeta);
      finalizeBendPointDragGesture(canvasElements.container);
    }
  });
}

// Helper: starts or queues shape resizing once the collaborative lock is owned.
function beginLockAwareResize(el, handleName, scenePos, selectFirst) {
  const norm = normalizeElementBounds(el);
  const initialBounds = {
    x: norm.x,
    y: norm.y,
    width: norm.width,
    height: norm.height,
    fontSize: el.fontSize,
    points: el.points ? el.points.map(p => [...p]) : null
  };
  const snapBefore = createSnapshot(getState());

  const activate = () => {
    if (selectFirst) {
      setSelectedElementIds([el.id]);
    }
    isResizing = true;
    hasSentEditingStart = false;
    activeResizeHandle = handleName;
    resizingElementId = el.id;
    initialResizeBounds = initialBounds;
    startScenePos = { ...scenePos };
    beforeGestureSnapshot = snapBefore;
  };

  tryBeginLockProtectedGesture({
    elementIds: [el.id],
    actionLabel: 'resize',
    startPos: scenePos,
    onActivate: activate,
    onApplyMove: (pos, meta) => applyResizeAtScenePos(pos, meta, getState()),
    onComplete: (op) => {
      activate();
      applyResizeAtScenePos(op.latestScenePos, op.lastEventMeta, getState());
      finalizeResizeGesture(canvasElements.container, getState());
    }
  });
}

// Helper: starts or queues element dragging once all required collaborative locks are owned.
function beginLockAwareElementDrag(elementsToDrag, initialPositions, scenePos, snapshotState) {
  const snapBefore = createSnapshot(snapshotState);

  const activate = () => {
    lastDragMoveLogAt = 0;
    dragInitialPositions = { ...initialPositions };
    isDraggingElements = true;
    hasSentEditingStart = false;
    startScenePos = { ...scenePos };
    beforeGestureSnapshot = snapBefore;
    console.log("[DRAG DEBUG] Gesture started", {
      elementIds: elementsToDrag
    });
  };

  tryBeginLockProtectedGesture({
    elementIds: elementsToDrag,
    actionLabel: 'move',
    startPos: scenePos,
    onActivate: activate,
    onApplyMove: (pos, meta) => applyElementDragAtScenePos(pos, meta),
    onComplete: (op) => {
      activate();
      applyElementDragAtScenePos(op.latestScenePos, op.lastEventMeta);
      finalizeElementDragGesture();
    },
    onAbort: () => {
      dragInitialPositions = {};
      isDraggingElements = false;
    }
  });
}

function applyBendPointDragAtScenePos(currentScenePos, eventMeta) {
  gestureHasMoved = true;
  const snapStep = getActiveSnapStep(eventMeta);
  const snapped = snapPointToGrid(currentScenePos.x, currentScenePos.y, snapStep);
  const newPx = Math.round(snapped.x - bendPointInitialOrigin.x);
  const newPy = Math.round(snapped.y - bendPointInitialOrigin.y);
  const newPoints = bendPointInitialPoints.map((p, i) =>
    i === bendPointIndex ? [newPx, newPy] : [...p]
  );
  const lastPt = newPoints[newPoints.length - 1];
  updateElement(bendPointElementId, { points: newPoints, width: lastPt[0], height: lastPt[1] });
}

function applyEndpointDragAtScenePos(currentScenePos, eventMeta, state) {
  gestureHasMoved = true;
  const snapStep = getActiveSnapStep(eventMeta);
  const snapped = snapPointToGrid(currentScenePos.x, currentScenePos.y, snapStep);
  const targetEl = state.elements.find(el => el.id === endpointDragElementId);
  if (!targetEl) return;

  const newPoints = endpointDragInitialPoints.map(p => [...p]);
  const origin = endpointDragInitialOrigin;

  if (endpointDragHandle === 'start') {
    const oldStartX = origin.x + newPoints[0][0];
    const oldStartY = origin.y + newPoints[0][1];
    const dx = snapped.x - oldStartX;
    const dy = snapped.y - oldStartY;
    const newOriginX = origin.x + dx;
    const newOriginY = origin.y + dy;
    const adjustedPoints = newPoints.map(([px, py], i) =>
      i === 0 ? [0, 0] : [Math.round(px - dx), Math.round(py - dy)]
    );
    const endPt = adjustedPoints[adjustedPoints.length - 1];
    updateElement(endpointDragElementId, {
      x: Math.round(newOriginX),
      y: Math.round(newOriginY),
      width: endPt[0],
      height: endPt[1],
      points: adjustedPoints
    });
  } else {
    const lastIdx = newPoints.length - 1;
    const newEndX = Math.round(snapped.x - origin.x);
    const newEndY = Math.round(snapped.y - origin.y);
    newPoints[lastIdx] = [newEndX, newEndY];
    updateElement(endpointDragElementId, {
      width: newEndX,
      height: newEndY,
      points: newPoints
    });
  }
}

function applyResizeAtScenePos(currentScenePos, eventMeta, state) {
  const dx = currentScenePos.x - startScenePos.x;
  const dy = currentScenePos.y - startScenePos.y;

  if (Math.abs(dx) > 0.5 || Math.abs(dy) > 0.5) {
    gestureHasMoved = true;
    if (!hasSentEditingStart) {
      sendSelectionUpdate(
        currentUserName,
        cursorId,
        Object.keys(getState().selectedElementIds),
        [resizingElementId]
      );
      hasSentEditingStart = true;
    }
  }

  const snapStep = getActiveSnapStep(eventMeta);
  let effectiveDx = dx;
  let effectiveDy = dy;
  if (snapStep > 1) {
    effectiveDx = snapToGrid(dx, snapStep);
    effectiveDy = snapToGrid(dy, snapStep);
  }

  const targetEl = state.elements.find(el => el.id === resizingElementId);
  if (targetEl) {
    const resizedUpdates = resizeElement(
      targetEl,
      activeResizeHandle,
      effectiveDx,
      effectiveDy,
      initialResizeBounds,
      { keepAspectRatio: Boolean(eventMeta?.shiftKey) }
    );
    updateElement(resizingElementId, resizedUpdates);
  }
}

function applyElementDragAtScenePos(currentScenePos, eventMeta) {
  let dx = currentScenePos.x - startScenePos.x;
  let dy = currentScenePos.y - startScenePos.y;

  if (Math.abs(dx) > 0.5 || Math.abs(dy) > 0.5) {
    gestureHasMoved = true;
    if (!hasSentEditingStart) {
      sendSelectionUpdate(
        currentUserName,
        cursorId,
        Object.keys(getState().selectedElementIds),
        Object.keys(dragInitialPositions)
      );
      hasSentEditingStart = true;
    }
  }

  const snapStep = getActiveSnapStep(eventMeta);
  if (snapStep <= 1) {
    const currentState = getState();
    const draggingElements = currentState.elements.filter(
      el => currentState.selectedElementIds[el.id] && !el.isDeleted
    );
    const { snapDx, snapDy, guides } = computeSnaps(
      draggingElements,
      currentState.elements,
      currentState.selectedElementIds,
      currentState.viewport.zoom
    );
    setSnapGuides(guides);
    dx += snapDx;
    dy += snapDy;
  } else {
    dx = snapToGrid(dx, snapStep);
    dy = snapToGrid(dy, snapStep);
    clearSnapGuides();
  }

  if (eventMeta?.shiftKey) {
    if (Math.abs(dx) > Math.abs(dy)) {
      dy = 0;
    } else {
      dx = 0;
    }
  }

  const updates = {};
  let primaryDraggedId = null;
  for (const id in dragInitialPositions) {
    const initial = dragInitialPositions[id];
    if (!primaryDraggedId) {
      primaryDraggedId = id;
    }
    updates[id] = {
      x: Math.round(initial.x + dx),
      y: Math.round(initial.y + dy)
    };
  }
  if (primaryDraggedId) {
    logDragPositionUpdate(primaryDraggedId, updates[primaryDraggedId]);
  }
  updateElements(updates);
}

function finalizeBendPointDragGesture(container) {
  if (gestureHasMoved && beforeGestureSnapshot) {
    pushUndoSnapshot(beforeGestureSnapshot, getState());
  }
  finishCollaborativeLockGesture();
  isDraggingBendPoint = false;
  bendPointElementId = null;
  bendPointIndex = null;
  bendPointInitialPoints = null;
  bendPointInitialOrigin = null;
  beforeGestureSnapshot = null;
  gestureHasMoved = false;
  if (container) container.style.cursor = 'default';
}

function finalizeEndpointDragGesture(container) {
  if (gestureHasMoved && beforeGestureSnapshot) {
    pushUndoSnapshot(beforeGestureSnapshot, getState());
  }
  finishCollaborativeLockGesture();
  isDraggingEndpoint = false;
  endpointDragElementId = null;
  endpointDragHandle = null;
  endpointDragInitialPoints = null;
  endpointDragInitialOrigin = null;
  beforeGestureSnapshot = null;
  gestureHasMoved = false;
  if (container) container.style.cursor = 'default';
}

function finalizeResizeGesture(container, state) {
  if (resizingElementId) {
    const el = state.elements.find(item => item.id === resizingElementId);
    if (el) {
      const normalized = normalizeElementBounds(el);
      updateElement(resizingElementId, normalized);
    }
  }
  if (gestureHasMoved && beforeGestureSnapshot) {
    pushUndoSnapshot(beforeGestureSnapshot, getState());
  }
  if (hasSentEditingStart) {
    sendSelectionUpdate(currentUserName, cursorId, Object.keys(getState().selectedElementIds), []);
  }
  hasSentEditingStart = false;
  beforeGestureSnapshot = null;
  gestureHasMoved = false;
  finishCollaborativeLockGesture();
  isResizing = false;
  activeResizeHandle = null;
  resizingElementId = null;
  initialResizeBounds = null;
  if (container) {
    container.style.cursor = 'default';
  }
}

function finalizeElementDragGesture() {
  const draggedIds = Object.keys(dragInitialPositions);
  clearSnapGuides();
  finishCollaborativeLockGesture();

  if (hasSentEditingStart) {
    sendSelectionUpdate(
      currentUserName,
      cursorId,
      Object.keys(getState().selectedElementIds),
      []
    );
  }

  console.log("[DRAG DEBUG] Gesture completed", {
    elementIds: draggedIds,
    moved: gestureHasMoved
  });

  hasSentEditingStart = false;
  if (gestureHasMoved && beforeGestureSnapshot) {
    pushUndoSnapshot(beforeGestureSnapshot, getState());
  }
  beforeGestureSnapshot = null;
  gestureHasMoved = false;
  isDraggingElements = false;
  dragInitialPositions = {};
}

// Handles pointermove: resizes shapes via handles, drags elements, resizes marquee, or draws shapes.
function handlePointerMove(event) {
  const state = getState();
  const container = canvasElements.container;

  

  // 0. Live Canvas Viewport Panning
  if (isPanning) {
    const dx = event.clientX - panStartScreen.x;
    const dy = event.clientY - panStartScreen.y;
    panByScreenDelta(dx, dy);
    panStartScreen = { x: event.clientX, y: event.clientY };
    return;
  }

  const containerRect = container.getBoundingClientRect();
  const currentScenePos = screenToScene(event.clientX, event.clientY, state.viewport, containerRect);

  // Track pointer movement while waiting for async collaborative lock approval.
  if (pendingPointerGesture && !pendingPointerGesture.completed) {
    pendingPointerGesture.latestScenePos = { ...currentScenePos };
    pendingPointerGesture.lastEventMeta = {
      ctrlKey: Boolean(event.ctrlKey),
      shiftKey: Boolean(event.shiftKey)
    };
    return;
  }

  // 0b. Live Bend-Point Dragging (moving an intermediate polyline point)
  if (isDraggingBendPoint && bendPointElementId !== null && bendPointIndex !== null && bendPointInitialPoints) {
    applyBendPointDragAtScenePos(currentScenePos, event);
    return;
  }

  // 1. Live Endpoint Dragging (line / arrow head or tail)
  if (isDraggingEndpoint && endpointDragElementId && endpointDragInitialPoints) {
    applyEndpointDragAtScenePos(currentScenePos, event, state);
    return;
  }

  // 2. Live Element Resizing via 8 Transform Handles
  if (isResizing && resizingElementId && initialResizeBounds) {
    applyResizeAtScenePos(currentScenePos, event, state);
    return;
  }

  // 2. Moving/Dragging Selected Elements
  if (isDraggingElements) {
    applyElementDragAtScenePos(currentScenePos, event);
    return;
  }

  // 3. Selection Marquee Box Drag
  if (isMarqueeSelecting && currentDraft) {
    currentDraft.width = currentScenePos.x - startScenePos.x;
    currentDraft.height = currentScenePos.y - startScenePos.y;
    setDraftElement({ ...currentDraft });

    // Select all elements whose bounds intersect the marquee box
    const intersectingIds = [];
    for (const el of state.elements) {
      if (doesElementIntersectBox(el, currentDraft)) {
        intersectingIds.push(el.id);
      }
    }
    setSelectedElementIds(intersectingIds);
    return;
  }

  // 4. Drawing Shapes & Freehand Strokes
  if (isDrawing && currentDraft) {
    // 4a. Freehand tool: stream new points into the active stroke
    if (currentDraft.type === 'freedraw') {
      currentDraft = addPencilPoint(currentDraft, currentScenePos.x, currentScenePos.y);
      setDraftElement(currentDraft);
      return;
    }

    // 4b. Basic shapes: calculate dx and dy with optional Shift-key constraints
    const snapStep = getActiveSnapStep(event);
    const snappedPos = snapPointToGrid(currentScenePos.x, currentScenePos.y, snapStep);
    let dx = snappedPos.x - startScenePos.x;
    let dy = snappedPos.y - startScenePos.y;

    if (event.shiftKey) {
      if (currentDraft.type === 'line' || currentDraft.type === 'arrow') {
        const angle = Math.atan2(dy, dx);
        const snappedAngle = Math.round(angle / (Math.PI / 4)) * (Math.PI / 4);
        const length = Math.hypot(dx, dy);
        dx = length * Math.cos(snappedAngle);
        dy = length * Math.sin(snappedAngle);
      } else {
        const maxDim = Math.max(Math.abs(dx), Math.abs(dy));
        dx = (dx < 0 ? -1 : 1) * maxDim;
        dy = (dy < 0 ? -1 : 1) * maxDim;
      }
    }

    currentDraft = {
      ...currentDraft,
      width: dx,
      height: dy
    };

    if (currentDraft.type === 'line' || currentDraft.type === 'arrow') {
      currentDraft.points = [[0, 0], [dx, dy]];
    }

    setDraftElement(currentDraft);
    return;
  }

  // 5. Hover Cursors in Selection Mode
  if (state.activeTool.type === 'selection' && !isDraggingElements && !isMarqueeSelecting && !isResizing && !isPanning && !isSpacePressed && !isDraggingEndpoint && !isDraggingBendPoint) {
    const selectedIds = Object.keys(state.selectedElementIds);

    if (selectedIds.length === 1) {
      const selectedEl = state.elements.find(el => el.id === selectedIds[0]);
      if (selectedEl && (selectedEl.type === 'line' || selectedEl.type === 'arrow')) {
        // Intermediate (bend) point handle → move cursor
        const intHit = hitTestLineIntermediateHandles(currentScenePos.x, currentScenePos.y, selectedEl, state.viewport.zoom);
        if (intHit) { container.style.cursor = 'move'; return; }
        // Endpoint handle → crosshair
        const epHit = hitTestLineEndpointHandles(currentScenePos.x, currentScenePos.y, selectedEl, state.viewport.zoom);
        if (epHit) { container.style.cursor = 'crosshair'; return; }
        // Segment midpoint (insert) → cell cursor signals "add"
        const midHit = hitTestLineMidpointHandles(currentScenePos.x, currentScenePos.y, selectedEl, state.viewport.zoom);
        if (midHit) { container.style.cursor = 'cell'; return; }
      } else if (selectedEl) {
        const handleHit = hitTestTransformHandles(currentScenePos.x, currentScenePos.y, selectedEl, state.viewport.zoom);
        if (handleHit) { container.style.cursor = handleHit.cursor; return; }
      }
    }

    const hoverHit = hitTestElements(currentScenePos.x, currentScenePos.y, state.elements, state.viewport.zoom);
    container.style.cursor = hoverHit ? 'move' : 'default';
  }
}

// Handles pointerup: finalizes shape creation, commits moved elements, closes marquee, or normalizes resized elements.
function handlePointerUp(event) {
  const container = canvasElements.container;

  // 0. Finalize Viewport Panning
  if (isPanning) {
    isPanning = false;
    if (container) {
      const state = getState();
      container.style.cursor = (isSpacePressed || state.activeTool.type === 'hand')
        ? 'grab'
        : (state.activeTool.type === 'selection' ? 'default' : 'crosshair');
    }
    return;
  }

  // Release pointer capture on container so pointer tracking is fully released
  if (container && container.releasePointerCapture && event && event.pointerId !== undefined) {
    try {
      if (container.hasPointerCapture(event.pointerId)) {
        container.releasePointerCapture(event.pointerId);
      }
    } catch (err) {}
  }

  const state = getState();

  // Handle release while still waiting for async collaborative lock approval.
  if (pendingPointerGesture) {
    if (!pendingPointerGesture.completed) {
      const movedDist = Math.hypot(
        pendingPointerGesture.latestScenePos.x - pendingPointerGesture.startScenePos.x,
        pendingPointerGesture.latestScenePos.y - pendingPointerGesture.startScenePos.y
      );
      if (movedDist < 1) {
        // Pure click without drag movement: release the lock once granted and stop.
        abortPendingPointerGesture();
      } else {
        // Fast drag released before WS lock ack: complete the move as soon as lock arrives.
        pendingPointerGesture.completed = true;
      }
    }
    return;
  }

  // 0a. Finalize Bend-Point Dragging
  if (isDraggingBendPoint) {
    finalizeBendPointDragGesture(container);
    return;
  }

  // 0. Finalize Endpoint Dragging
  if (isDraggingEndpoint) {
    finalizeEndpointDragGesture(container);
    return;
  }

  // 1. Finalize Resizing
  if (isResizing) {
    finalizeResizeGesture(container, state);
    return;
  }

  // 2. Finalize Dragging Elements
  if (isDraggingElements) {
    finalizeElementDragGesture();
    return;
  }

  // 3. Finalize Marquee Selection Box
  if (isMarqueeSelecting) {
    isMarqueeSelecting = false;
    currentDraft = null;
    clearDraftElement();
    return;
  }

  // 4. Finalize Shape Drawing
  if (!isDrawing || !currentDraft) {
    return;
  }

  isDrawing = false;

  // 4a. Commit Freehand Stroke
  if (currentDraft.type === 'freedraw') {
    const finalizedStroke = normalizeFreehandElement(currentDraft);
    if (finalizedStroke.points && finalizedStroke.points.length > 0) {
      const beforeSnap = createSnapshot(getState());
      addElement(finalizedStroke, true);
      setSelectedElementIds([finalizedStroke.id]);
      pushUndoSnapshot(beforeSnap, getState());
    }
    currentDraft = null;
    clearDraftElement();
    onShapeCommitted();
    return;
  }

  // 4b. Commit Basic Shapes
  let finalizedElement;

  if (currentDraft.type === 'line' || currentDraft.type === 'arrow') {
    finalizedElement = { ...currentDraft };
  } else {
    finalizedElement = normalizeElementBounds(currentDraft);
  }

  const size = Math.hypot(finalizedElement.width, finalizedElement.height);
  if (size > 4) {
    const beforeSnap = createSnapshot(getState());
    addElement(finalizedElement, true);
    setSelectedElementIds([finalizedElement.id]);
    pushUndoSnapshot(beforeSnap, getState());
  }

  currentDraft = null;
  clearDraftElement();
  onShapeCommitted();
}

// Safely resets any in-flight pointer gesture or lock reservation on pointercancel.
function handlePointerCancel(event) {
  const container = canvasElements.container;
  if (container && container.releasePointerCapture && event && event.pointerId !== undefined) {
    try {
      if (container.hasPointerCapture(event.pointerId)) {
        container.releasePointerCapture(event.pointerId);
      }
    } catch (err) {}
  }

  if (pendingPointerGesture) {
    console.warn("[DRAG DEBUG] Pointer gesture cancelled while awaiting lock", {
      elementIds: pendingPointerGesture.elementIds
    });
    abortPendingPointerGesture();
  }

  const state = getState();
  if (isDraggingBendPoint) {
    finalizeBendPointDragGesture(container);
  } else if (isDraggingEndpoint) {
    finalizeEndpointDragGesture(container);
  } else if (isResizing) {
    finalizeResizeGesture(container, state);
  } else if (isDraggingElements) {
    finalizeElementDragGesture();
  }

  isPanning = false;
  isSpacePressed = false;
  isMarqueeSelecting = false;
  isDrawing = false;
  currentDraft = null;
  clearDraftElement();
  clearSnapGuides();
  if (container) {
    updateCanvasCursor(state.activeTool.type);
  }
}

// Cleans up active pointer gestures if browser focus is stolen before pointerup arrives.
function handleWindowBlur() {
  if (
    !pendingPointerGesture &&
    !isDraggingElements &&
    !isResizing &&
    !isDraggingEndpoint &&
    !isDraggingBendPoint &&
    !isDrawing &&
    !isMarqueeSelecting &&
    !isPanning &&
    !isSpacePressed
  ) {
    return;
  }
  handlePointerCancel(null);
}

// Handles double-click events and checks collaborative lock ownership.
function handleDoubleClick(event) {

    // Allow double-clicking inside the active textarea to select words without re-triggering editor launch.
    if (isEditingText() || (event.target && event.target.tagName === 'TEXTAREA')) {
        return;
    }

    const state = getState();
    if (state.isReadOnly) {
        return;
    }
    const container = canvasElements.container;

    if (!container) return;

    const containerRect = container.getBoundingClientRect();

    const scenePos = screenToScene(
        event.clientX,
        event.clientY,
        state.viewport,
        containerRect
    );

    const hitElement = hitTestElements(
        scenePos.x,
        scenePos.y,
        state.elements,
        state.viewport.zoom
    );

    if (!hitElement) return;

    // Only existing text and line/arrow labels need editing locks.
    if (
        hitElement.type !== 'text' &&
        hitElement.type !== 'line' &&
        hitElement.type !== 'arrow'
    ) {
        return;
    }

    // Check whether another collaborator currently owns this element.
    const currentLock = collaborativeLocks.get(hitElement.id);

    if (currentLock && currentLock.clientId !== cursorId) {
        console.warn(
            "[Lock] Another collaborator owns this element:",
            hitElement.id
        );
        showCollaborationNotice(
            `Cannot edit: ${currentLock.username || 'another collaborator'} is currently editing this element.`
        );
        pendingTextEditElementId = null;
        return;
    }

    // Helper to launch the inline text editor with lock retention and collaborator notifications.
    function launchEditor(element) {
        activeGestureLockIds.add(element.id);
        setSelectedElementIds([element.id]);

        // Broadcast editing status to other collaborators
        sendSelectionUpdate(
            currentUserName,
            cursorId,
            [element.id],
            [element.id]
        );

        startTextEditor({
            existingElement: element,
            onClose: () => {
                sendSelectionUpdate(
                    currentUserName,
                    cursorId,
                    Object.keys(getState().selectedElementIds),
                    []
                );
                finishCollaborativeLockGesture();
            }
        });
    }

    // In single-user mode (no active collaboration connection), open editor immediately.
    if (!isCollaborationConnected()) {
        pendingTextEditElementId = null;
        launchEditor(hitElement);
        return;
    }

    // Remember which element we want to edit while verifying/waiting for backend lock approval.
    pendingTextEditElementId = hitElement.id;
    releaseAfterGrant.delete(hitElement.id);

    // Always route through ensureCollaborativeLocks so releasingLocks and deferredReleaseTimers are respected.
    if (ensureCollaborativeLocks([hitElement.id])) {
        pendingTextEditElementId = null;
        launchEditor(hitElement);
        return;
    }
}

// Handles context menu (right-click): selects clicked element and displays layer/object action menu.
function handleContextMenu(event) {
  event.preventDefault();
  const state = getState();
  const container = canvasElements.container;
  if (!container) return;

  const containerRect = container.getBoundingClientRect();
  const scenePos = screenToScene(event.clientX, event.clientY, state.viewport, containerRect);

  // Use the inclusive version so right-clicking a locked element still offers Unlock.
  const hitElement = hitTestElementsIncludingLocked(scenePos.x, scenePos.y, state.elements, state.viewport.zoom);

  if (hitElement) {
    if (hitElement.isLocked) {
      // For locked elements: don't select them, but open context menu so user can unlock.
      showContextMenu(event.clientX, event.clientY, scenePos, hitElement.id);
    } else {
      if (!state.selectedElementIds[hitElement.id]) {
        setSelectedElementIds([hitElement.id]);
      }
      showContextMenu(event.clientX, event.clientY, scenePos);
    }
  } else {
    // Empty canvas right-click — show for paste / grid toggle
    showContextMenu(event.clientX, event.clientY, scenePos);
  }
}

// Handles wheel events: pointer-centered zoom (Ctrl+Wheel / Pinch) and canvas panning (Wheel / Trackpad).
function handleWheel(event) {
  event.preventDefault();
  if (isEditingText()) {
    commitTextEditor();
  }
  const state = getState();

  if (event.ctrlKey || event.metaKey) {
    // Pointer-Centered Zoom
    const zoomFactor = Math.pow(0.995, event.deltaY);
    const targetZoom = state.viewport.zoom * zoomFactor;
    zoomAtPointer(event.clientX, event.clientY, targetZoom);
  } else {
    // Canvas Viewport Panning via two-finger trackpad or wheel
    let dx = -event.deltaX;
    let dy = -event.deltaY;
    if (event.shiftKey && event.deltaX === 0) {
      // Shift + vertical scroll wheel scrolls horizontally
      dx = -event.deltaY;
      dy = 0;
    }
    panByScreenDelta(dx, dy);
  }
}

// Tracks spacebar key down to temporarily activate pan cursor and interaction.
function handleGlobalKeyDown(event) {
  if (event.code === 'Space' && !isSpacePressed) {
    const activeElement = document.activeElement;
    const isInputActive =
      activeElement &&
      (activeElement.tagName === 'INPUT' ||
        activeElement.tagName === 'TEXTAREA' ||
        activeElement.isContentEditable);

    if (!isInputActive) {
      isSpacePressed = true;
      if (!isPanning && canvasElements.container) {
        canvasElements.container.style.cursor = 'grab';
      }
    }
  }
}

// Tracks spacebar key up to restore active tool cursor.
function handleGlobalKeyUp(event) {
  if (event.code === 'Space') {
    isSpacePressed = false;
    if (!isPanning && canvasElements.container) {
      const state = getState();
      updateCanvasCursor(state.activeTool.type);
    }
  }
}

// Initializes the application once the DOM is ready.
async function initializeApp() {
  console.log('[Excalidraw Vanilla] Initializing Stage 11 Application...');

  // Setup the two canvases by passing their element IDs.
  const isReady = setupCanvases('canvas-container', 'static-canvas', 'interactive-canvas');

  if (!isReady) {
    console.error('[Excalidraw Vanilla] Initialization aborted due to missing canvas elements.');
    return;
  }

  // Subscribe renderers to state changes: whenever state updates, re-render both layers and auto-save.
  subscribe(s => {
    renderStaticScene();
    renderInteractiveScene();
    debouncedSaveToLocalStorage(s);
  });

  // Initial sizing and DPR buffer setup.
  resizeCanvases();

  // Load saved scene from localStorage if present, otherwise seed demonstration elements
  const savedScene = loadFromLocalStorage();
  const state = getState();
  if (savedScene && Array.isArray(savedScene.elements) && savedScene.elements.length > 0) {
    state.elements = savedScene.elements;
    state.selectedElementIds = {};
    if (savedScene.appState) {
      if (typeof savedScene.appState.viewBackgroundColor === 'string') {
        state.viewBackgroundColor = savedScene.appState.viewBackgroundColor;
      }
      if (typeof savedScene.appState.gridSize === 'number') {
        state.gridSize = savedScene.appState.gridSize;
      }
      if (typeof savedScene.appState.showGrid === 'boolean') {
        state.showGrid = savedScene.appState.showGrid;
      }
      if (savedScene.appState.viewport) {
        state.viewport = { ...state.viewport, ...savedScene.appState.viewport };
      }
      if (savedScene.appState.elementProperties) {
        state.elementProperties = { ...state.elementProperties, ...savedScene.appState.elementProperties };
      }
    }
    clearHistory();
    console.log(`[LocalStorage] Restored ${state.elements.length} elements from browser storage.`);
  } else {
    seedDemonstrationElements();
  }

  // Theme + readable default strokes before UI panels first sync
  initTheme();

  // Initialize toolbar UI immediately if already in DOM, or load template as fallback.
  const toolbarContainer = document.getElementById('toolbar-container');
  if (toolbarContainer && toolbarContainer.querySelector('.tool-btn')) {
    initToolbarUI();
  } else {
    const toolbarLoaded = await loadComponent('toolbar-container', 'components/toolbar.html');
    if (toolbarLoaded) {
      initToolbarUI();
    }
  }

  // Initialize properties panel UI immediately if already in DOM, or load template as fallback.
  const propsContainer = document.getElementById('properties-panel-container');
  if (propsContainer && propsContainer.querySelector('.properties-panel')) {
    initPropertiesPanel();
  } else {
    const propertiesLoaded = await loadComponent('properties-panel-container', 'components/properties-panel.html');
    if (propertiesLoaded) {
      initPropertiesPanel();
    }
  }

  // Initialize bottom-left zoom controls UI
  initZoomControls();

  // Initialize right-click context menu UI
  initContextMenu();

  // Initialize bottom-right status bar and persistence indicator
  initStatusBar();

  // Initialize topbar, hamburger main menu, open/save/export triggers
  initTopbar();

  // Initialize export image modal dialog
  initExportDialog();

  // Initialize drag & drop file loading on canvas container
  initDragAndDrop(canvasElements.container, content => {
    if (!getState().isReadOnly && loadFromJsonString(content, getState(), notify)) {
      saveToLocalStorage(getState());
    }
  });

  // Register global hotkeys (1-8, V, R, D, O, A, L, P, T, E, H, Q, Ctrl++, Ctrl+-, Ctrl+0, Ctrl+[, Ctrl+], Ctrl+S, Ctrl+O, Ctrl+Shift+E).
  initKeyboardShortcuts();

  // Route Undo/Redo and Delete through collaborative lock verification when connected.
  registerHistoryActionHandler(handleCollaborativeHistoryAction);
  registerDeleteActionHandler(handleCollaborativeDeleteAction);

  // Attach window resize listener.
  window.addEventListener('resize', resizeCanvases);

  // Attach pointer events to container and window; handle pointercancel and window blur explicitly
  const container = canvasElements.container;
  container.addEventListener('pointerdown', handlePointerDown);
  window.addEventListener('pointermove', handlePointerMove);
  window.addEventListener('pointerup', handlePointerUp);
  window.addEventListener('pointercancel', handlePointerCancel);
  container.addEventListener('pointercancel', handlePointerCancel);
  window.addEventListener('mouseup', handlePointerUp);
  window.addEventListener('blur', handleWindowBlur);
  container.addEventListener('dblclick', handleDoubleClick);

  // Right-click context menu listener
  container.addEventListener('contextmenu', handleContextMenu);

  // Wheel events for pointer-centered zoom and trackpad panning
  container.addEventListener('wheel', handleWheel, { passive: false });

  // Spacebar tracking for canvas panning
  // 14. Initialize floating action toolbar (appears above selected elements)
  initFloatingToolbar();

  // 15. Initialize layers panel (toggle with Ctrl+Shift+H or layers button)
  initLayersPanel();

  window.addEventListener('keydown', handleGlobalKeyDown);
  window.addEventListener('keyup', handleGlobalKeyUp);

  // Initial paint (subscribers are registered; scene was loaded before first notify)
  notify();

  let isApplyingRemoteUpdate = false;

  let previousElements = JSON.stringify(getState().elements);

  // Remember the previous local selection.
let previousSelectedElementIds = JSON.stringify(
    Object.keys(getState().selectedElementIds).sort()
);



// Remember when we last sent a cursor update.
let lastCursorSentAt = 0;

// Track mouse movement over the canvas.
window.addEventListener("pointermove", (event) => {

    const container = canvasElements.container;

    // Ignore mouse movements outside the canvas.
    if (!container || !container.contains(event.target)) {
        return;
    }

    // Limit cursor updates to approximately 20 per second.
    const now = Date.now();

    if (now - lastCursorSentAt < 50) {
        return;
    }

    lastCursorSentAt = now;

    // Get the current canvas state.
    const state = getState();

    // Get the canvas container's screen boundaries.
    const containerRect = container.getBoundingClientRect();

    // Convert mouse screen coordinates into scene coordinates.
    const scenePos = screenToScene(
        event.clientX,
        event.clientY,
        state.viewport,
        containerRect
    );

    // Send cursor position to other users.
    sendCursorUpdate(
        currentUserName,
        cursorId,
        scenePos.x,
        scenePos.y
    );
});


// Get collaborators UI elements.
const collaboratorsToggle = document.getElementById("collaborators-toggle");
const collaboratorsPanel = document.getElementById("collaborators-panel");
const collaboratorsWrapper = document.querySelector(".collaborators-wrapper");

// Open and close the collaborators panel.
collaboratorsToggle.addEventListener("click", (event) => {

    event.stopPropagation();

    const isOpen = collaboratorsToggle.getAttribute("aria-expanded") === "true";

    collaboratorsPanel.hidden = isOpen;

    collaboratorsToggle.setAttribute(
        "aria-expanded",
        String(!isOpen)
    );
});

// Close when clicking outside.
document.addEventListener("click", (event) => {

    if (!collaboratorsWrapper.contains(event.target)) {

        collaboratorsPanel.hidden = true;

        collaboratorsToggle.setAttribute("aria-expanded", "false");
    }
});

// Close when pressing Escape.
document.addEventListener("keydown", (event) => {

    if (event.key === "Escape") {

        collaboratorsPanel.hidden = true;

        collaboratorsToggle.setAttribute("aria-expanded", "false");
    }
});

// Stores remote cursor elements using their unique cursor IDs.
const remoteCursors = new Map();


// Remember deletion versions to support restoring elements through Undo.
const knownDeletionVersions = new Map();

function resetCollaborationPresenceUI() {
    const countElement = document.getElementById("collaborators-count");
    const avatarList = document.getElementById("collaborators-list");
    const panelList = document.getElementById("collaborators-panel-list");
    if (countElement) countElement.textContent = "0 online";
    if (avatarList) avatarList.replaceChildren();
    if (panelList) panelList.replaceChildren();
}

// Connect to an authorized drawing room using short-lived server-issued credentials.
let latestRoomConnectSeq = 0;

function abortAllActiveEditsForReadOnly() {
    if (syncTimer !== null) {
        clearTimeout(syncTimer);
        syncTimer = null;
    }
    pendingUpserts.clear();
    pendingDeletions.clear();

    pendingTextEditElementId = null;
    if (isEditingText()) {
        cancelTextEditor();
    }

    if (pendingPointerGesture) {
        abortPendingPointerGesture();
    }
    if (pendingHistoryOperation) {
        if (pendingHistoryOperation.timeoutId) {
            clearTimeout(pendingHistoryOperation.timeoutId);
        }
        pendingHistoryOperation = null;
    }
    if (pendingDeleteOperation) {
        if (pendingDeleteOperation.timeoutId) {
            clearTimeout(pendingDeleteOperation.timeoutId);
        }
        pendingDeleteOperation = null;
    }

    const hadMutatingGesture =
        isDraggingElements ||
        isResizing ||
        isDraggingEndpoint ||
        isDraggingBendPoint;

    if (hadMutatingGesture && Array.isArray(beforeGestureSnapshot)) {
        const state = getState();
        isApplyingRemoteUpdate = true;
        try {
            state.elements = beforeGestureSnapshot.map(el => ({ ...el }));
            previousElements = JSON.stringify(state.elements);
            notify();
        } finally {
            isApplyingRemoteUpdate = false;
        }
    }

    isDraggingElements = false;
    hasSentEditingStart = false;
    dragInitialPositions = {};
    isResizing = false;
    activeResizeHandle = null;
    resizingElementId = null;
    initialResizeBounds = null;
    isDraggingEndpoint = false;
    endpointDragElementId = null;
    endpointDragHandle = null;
    endpointDragInitialPoints = null;
    endpointDragInitialOrigin = null;
    isDraggingBendPoint = false;
    bendPointElementId = null;
    bendPointIndex = null;
    bendPointInitialPoints = null;
    bendPointInitialOrigin = null;
    beforeGestureSnapshot = null;
    gestureHasMoved = false;

    isDrawing = false;
    isMarqueeSelecting = false;
    currentDraft = null;
    clearDraftElement();
    clearSnapGuides();

    for (const [elId, lock] of collaborativeLocks.entries()) {
        if (lock && lock.clientId === cursorId) {
            collaborativeLocks.delete(elId);
        }
    }
    pendingLockRequests.clear();
    deniedLockRequests.clear();
    releaseAfterGrant.clear();
    pendingLockGestureIds.clear();
    activeGestureLockIds.clear();
    releasingLocks.clear();
}

function applyCollaborationRole(role, previousRole = null) {
    const readOnly = role === "VIEWER";
    setCollaborationCanEdit(!readOnly);
    if (readOnly) {
        abortAllActiveEditsForReadOnly();
        setReadOnlyMode(true);
        if (canvasElements.container) {
            updateCanvasCursor(getState().activeTool.type);
        }
        if (previousRole && previousRole !== "VIEWER") {
            showCollaborationNotice("Your room role changed to VIEWER (read-only). Editing is now disabled.");
        }
    } else {
        setReadOnlyMode(false);
        if (canvasElements.container) {
            updateCanvasCursor(getState().activeTool.type);
        }
        if (previousRole === "VIEWER" && (role === "EDITOR" || role === "OWNER")) {
            showCollaborationNotice(`Your room role changed to ${role}. Editing is now enabled.`);
        }
    }
}

async function connectAuthorizedRoom(targetRoomId) {
    const connectSeq = ++latestRoomConnectSeq;
    await waitForAuthReady();
    if (connectSeq !== latestRoomConnectSeq) {
        return;
    }

    await disconnectDrawingRoom().catch(() => {});
    if (connectSeq !== latestRoomConnectSeq) {
        return;
    }

    resetCollaborationLockState();
    remoteCursors.forEach(el => el.remove());
    remoteCursors.clear();
    remoteSelections.clear();
    knownDeletionVersions.clear();
    resetCollaborationPresenceUI();

    await connectDrawingRoom(
        targetRoomId,

    // 1. Handles received drawing updates.
    (message) => {

        if (!Array.isArray(message.elements)) {
            return;
        }

        const state = getState();

        isApplyingRemoteUpdate = true;

        try {

            state.elements = message.elements;

            const receivedIds = new Set(
                message.elements.map(element => element.id)
            );

            for (const id of Object.keys(state.selectedElementIds)) {
                if (!receivedIds.has(id)) {
                    delete state.selectedElementIds[id];
                }
            }

            notify();

        } finally {

            previousElements = JSON.stringify(state.elements);
            isApplyingRemoteUpdate = false;

        }
    },

    // 2. Pass the current user's name.
    currentUserName,

    // 3. Handle online-user updates.
    (usernames) => {
    if (!Array.isArray(usernames)) {
        return;
    }

    console.log("[Presence] Current online users:", usernames);

    const countElement = document.getElementById("collaborators-count");
    const avatarList = document.getElementById("collaborators-list");
    const panelList = document.getElementById("collaborators-panel-list");
    if (!countElement || !avatarList || !panelList) {
        return;
    }

    // Update online count.
    countElement.textContent = `${usernames.length} online`;

    // Clear previous avatars and names.
    avatarList.replaceChildren();
    panelList.replaceChildren();

    // Create an avatar and a name entry for each session.
    usernames.forEach((username) => {

        const name = String(username || "Guest");

        // Create avatar.
        const avatar = document.createElement("div");
        avatar.className = "collaborator-avatar";
        avatar.textContent = name.charAt(0).toUpperCase();
        avatar.title = name;

        avatarList.appendChild(avatar);

        // Create collaborator row.
        const row = document.createElement("div");
        row.className = "collaborator-row";

        const status = document.createElement("span");
        status.className = "collaborator-status";

        const nameElement = document.createElement("span");
        nameElement.className = "collaborator-name";
        nameElement.textContent = name;

        row.appendChild(status);
        row.appendChild(nameElement);

        panelList.appendChild(row);
    });

},

// 4. Handle cursor updates from other users.
(cursorMessage) => {

  

    

if (!cursorMessage || cursorMessage.cursorId === cursorId) {
    
    return;
}

// Check whether the required HTML elements exist.
const cursorLayer = document.getElementById("remote-cursors-layer");
const container = canvasElements.container;






    // Find an existing cursor using its WebSocket session ID.
let cursorElement = remoteCursors.get(cursorMessage.sessionId);

    // Create the cursor only once.
    if (!cursorElement) {

        cursorElement = document.createElement("div");
        cursorElement.className = "remote-cursor";

        const cursorIcon = document.createElement("div");
        cursorIcon.className = "remote-cursor-icon";

        const cursorLabel = document.createElement("span");
        cursorLabel.className = "remote-cursor-label";

        cursorElement.appendChild(cursorIcon);
        cursorElement.appendChild(cursorLabel);

        cursorLayer.appendChild(cursorElement);

        remoteCursors.set(cursorMessage.sessionId, cursorElement);
    }

    // Update username.
    const label = cursorElement.querySelector(".remote-cursor-label");
    label.textContent = cursorMessage.sender || "Guest";

    // Convert scene coordinates into our screen coordinates.
    const state = getState();
    const containerRect = container.getBoundingClientRect();

    const screenPos = sceneToScreen(
        cursorMessage.x,
        cursorMessage.y,
        state.viewport,
        containerRect
    );

    // Position the cursor.
    cursorElement.style.left =
        `${screenPos.x - containerRect.left}px`;

    cursorElement.style.top =
        `${screenPos.y - containerRect.top}px`;
},

// 6. Remove a collaborator's cursor when they disconnect.
(sessionId) => {

    const cursorElement = remoteCursors.get(sessionId);

    if (cursorElement) {
        cursorElement.remove();
        remoteCursors.delete(sessionId);
    }

    // Remove this collaborator's remote selection.
    remoteSelections.delete(sessionId);

// Refresh the canvas to remove their selection outline.
      notify();
},

// 7. Handle incremental drawing updates from other users.
(message) => {

    if (!message) return;

    const state = getState();

    isApplyingRemoteUpdate = true;

    try {

        // Create a map of our existing elements.
        const elementsMap = new Map(
            state.elements.map(element => [element.id, element])
        );

        // Apply accepted additions and modifications.
        const upserts = message.upsertedElements || [];

        for (const incoming of upserts) {

            if (!incoming || !incoming.id) continue;

            const existing = elementsMap.get(incoming.id);

            const incomingVersion = Number(incoming.version || 0);
            const existingVersion = Number(existing?.version || 0);

            // The backend's accepted update is authoritative at equal versions too.
            if (!existing || incomingVersion >= existingVersion) {
                if (existing && (existing.x !== incoming.x || existing.y !== incoming.y) && incoming.version === existing.version) {
                    console.warn("[DRAG DEBUG] Server restored authoritative element position", {
                        elementId: incoming.id,
                        version: incoming.version,
                        from: { x: existing.x, y: existing.y },
                        to: { x: incoming.x, y: incoming.y }
                    });
                }
                elementsMap.set(incoming.id, incoming);
            }
        }

        // Apply accepted deletions.
        const deletions = message.deletedElementVersions || {};

        for (const [elementId, deletionVersion] of Object.entries(deletions)) {

          // Remember the latest deletion version received from the backend.
            const numericDeletionVersion = Number(deletionVersion);

            const previousDeletionVersion =
                knownDeletionVersions.get(elementId) || 0;

            knownDeletionVersions.set(
                elementId,
                Math.max(previousDeletionVersion, numericDeletionVersion)
            );

            const existing = elementsMap.get(elementId);
            const existingVersion = Number(existing?.version || 0);

           if (numericDeletionVersion >= existingVersion)  {
                elementsMap.delete(elementId);
            }
        }

        // Convert the map back into the elements array.
        state.elements = Array.from(elementsMap.values());

        // Remove deleted elements from the current selection.
        for (const id of Object.keys(state.selectedElementIds)) {
            if (!elementsMap.has(id)) {
                delete state.selectedElementIds[id];
            }
        }

        notify();

    } finally {

        previousElements = JSON.stringify(state.elements);
        isApplyingRemoteUpdate = false;

    }
},

  // 8. Handle selection and active-editing updates.
(message) => {

    if (!message || !message.sessionId) {
        return;
    }

    // Ignore our own messages.
    if (message.clientId === cursorId) {
        return;
    }

    // Get this collaborator's previous state.
    const previousSelection = remoteSelections.get(message.sessionId);

    // Store the updated selection and editing information.
    remoteSelections.set(message.sessionId, {
        sender: message.sender || "Guest",
        clientId: message.clientId,

        selectedElementIds: Array.isArray(message.selectedElementIds)
            ? message.selectedElementIds
            : previousSelection?.selectedElementIds || [],

        // Preserve the previous editing state when this is only
        // a normal selection update.
        editingElementIds: Array.isArray(message.editingElementIds)
            ? message.editingElementIds
            : previousSelection?.editingElementIds || []
    });

    notify();
},

// 9. Handle collaborative lock updates.
(message) => {

    if (!message || !message.elementId) {
        return;
    }

    if (message.action === "LOCKED") {
        const isMine = message.clientId === cursorId;
        if (isMine || (pendingPointerGesture && pendingPointerGesture.elementIds.includes(message.elementId))) {
            console.log("[DRAG DEBUG] Lock response", {
                elementId: message.elementId,
                action: message.action,
                granted: isMine,
                owner: message.username
            });
        }

        collaborativeLocks.set(message.elementId, {
            sessionId: message.sessionId,
            clientId: message.clientId,
            username: message.username || "Guest"
        });

        if (message.clientId === cursorId) {

            pendingLockRequests.delete(message.elementId);
            deniedLockRequests.delete(message.elementId);
            releasingLocks.delete(message.elementId);

            // If gesture ended before lock grant arrived, release it immediately (unless claimed by pending op).
            if (releaseAfterGrant.has(message.elementId)) {
                releaseAfterGrant.delete(message.elementId);
                const neededForPendingOp =
                    pendingTextEditElementId === message.elementId ||
                    (pendingPointerGesture &&
                     pendingPointerGesture.elementIds.includes(message.elementId)) ||
                    (pendingHistoryOperation &&
                     pendingHistoryOperation.affectedIds.includes(message.elementId)) ||
                    (pendingDeleteOperation &&
                     pendingDeleteOperation.selectedIds.includes(message.elementId));
                if (!neededForPendingOp) {
                    releaseLockWithTracking(message.elementId);
                    notify();
                    return;
                }
            }

            // Clear any previous reservation timer.
            const existingTimer = lockReservationTimers.get(message.elementId);
            if (existingTimer) {
                clearTimeout(existingTimer);
            }

            // Give the user 15 seconds to begin editing.
            const timerId = setTimeout(() => {
                const currentLock = collaborativeLocks.get(message.elementId);

                // Release only if this browser still owns the lock
                // and has not started an editing gesture.
                if (
                    currentLock?.clientId === cursorId &&
                    !activeGestureLockIds.has(message.elementId) &&
                    pendingTextEditElementId !== message.elementId &&
                    !(pendingPointerGesture && pendingPointerGesture.elementIds.includes(message.elementId)) &&
                    !(pendingHistoryOperation && pendingHistoryOperation.affectedIds.includes(message.elementId)) &&
                    !(pendingDeleteOperation && pendingDeleteOperation.selectedIds.includes(message.elementId))
                ) {
                    releaseLockWithTracking(message.elementId);
                }

                lockReservationTimers.delete(message.elementId);
            }, 15000);

            lockReservationTimers.set(message.elementId, timerId);

            // Resume or complete pending pointer gesture once all affected locks are owned.
            if (
                pendingPointerGesture &&
                pendingPointerGesture.elementIds.includes(message.elementId)
            ) {
                const allReady = pendingPointerGesture.elementIds.every(id => {
                    const l = collaborativeLocks.get(id);
                    return l && l.clientId === cursorId && !releasingLocks.has(id);
                });

                if (allReady) {
                    const op = pendingPointerGesture;
                    pendingPointerGesture = null;
                    if (op.timeoutId) {
                        clearTimeout(op.timeoutId);
                    }
                    activateLockOwnedIds(op.elementIds);
                    if (op.completed) {
                        op.onComplete(op);
                    } else {
                        op.onActivate();
                        if (
                            typeof op.onApplyMove === 'function' &&
                            (op.latestScenePos.x !== op.startScenePos.x || op.latestScenePos.y !== op.startScenePos.y)
                        ) {
                            op.onApplyMove(op.latestScenePos, op.lastEventMeta);
                        }
                    }
                }
            }

            // Execute pending Undo/Redo once all affected element locks are owned.
            if (
                pendingHistoryOperation &&
                pendingHistoryOperation.affectedIds.includes(message.elementId)
            ) {
                const allReady = pendingHistoryOperation.affectedIds.every(id => {
                    const l = collaborativeLocks.get(id);
                    return l && l.clientId === cursorId && !releasingLocks.has(id);
                });

                if (allReady) {
                    const op = pendingHistoryOperation;
                    pendingHistoryOperation = null;
                    if (op.timeoutId) {
                        clearTimeout(op.timeoutId);
                    }
                    executeWithOwnedLocks(op.affectedIds, op.executeLocalHistory);
                }
            }

            // Execute pending Delete once all selected element locks are owned.
            if (
                pendingDeleteOperation &&
                pendingDeleteOperation.selectedIds.includes(message.elementId)
            ) {
                const allReady = pendingDeleteOperation.selectedIds.every(id => {
                    const l = collaborativeLocks.get(id);
                    return l && l.clientId === cursorId && !releasingLocks.has(id);
                });

                if (allReady) {
                    const op = pendingDeleteOperation;
                    pendingDeleteOperation = null;
                    if (op.timeoutId) {
                        clearTimeout(op.timeoutId);
                    }
                    executeWithOwnedLocks(op.selectedIds, () => op.executeLocalDelete(op.selectedIds));
                }
            }

            // Open the text editor once this browser receives the lock.
            if (pendingTextEditElementId === message.elementId) {

                const state = getState();
                const element = state.elements.find(el => el.id === message.elementId);

                pendingTextEditElementId = null;

                if (element) {
                    // Cancel idle reservation timer while actively editing
                    const resTimer = lockReservationTimers.get(message.elementId);
                    if (resTimer) {
                        clearTimeout(resTimer);
                        lockReservationTimers.delete(message.elementId);
                    }

                    // Keep the lock active throughout text editing.
                    activeGestureLockIds.add(element.id);

                    // Select the element before editing
                    setSelectedElementIds([element.id]);

                    // Broadcast editing status to other collaborators
                    sendSelectionUpdate(
                        currentUserName,
                        cursorId,
                        [element.id],
                        [element.id]
                    );

                    startTextEditor({
                        existingElement: element,
                        onClose: () => {
                            sendSelectionUpdate(
                                currentUserName,
                                cursorId,
                                Object.keys(getState().selectedElementIds),
                                []
                            );
                            finishCollaborativeLockGesture();
                        }
                    });
                }
            }
        } else {
            // Another collaborator acquired the lock
            if (pendingTextEditElementId === message.elementId) {
                console.warn("[Lock] Another collaborator acquired the lock before us:", message.elementId);
                pendingTextEditElementId = null;
            }
            if (
                pendingPointerGesture &&
                pendingPointerGesture.elementIds.includes(message.elementId)
            ) {
                abortPendingPointerGesture(
                    `Cannot ${pendingPointerGesture.actionLabel}: ${message.username || 'another collaborator'} is currently editing an affected element.`
                );
            }
            if (
                pendingHistoryOperation &&
                pendingHistoryOperation.affectedIds.includes(message.elementId)
            ) {
                const actionLabel = pendingHistoryOperation.action === 'undo' ? 'undo' : 'redo';
                abortPendingHistoryOperation(
                    `Cannot ${actionLabel}: ${message.username || 'another collaborator'} is currently editing an affected element.`
                );
            }
            if (
                pendingDeleteOperation &&
                pendingDeleteOperation.selectedIds.includes(message.elementId)
            ) {
                abortPendingDeleteOperation(
                    `Cannot delete: ${message.username || 'another collaborator'} is currently editing an affected element.`
                );
            }
        }

    } else if (message.action === "UNLOCKED") {

        collaborativeLocks.delete(message.elementId);
        pendingLockRequests.delete(message.elementId);
        deniedLockRequests.delete(message.elementId);
        releaseAfterGrant.delete(message.elementId);

        const resTimer = lockReservationTimers.get(message.elementId);
        if (resTimer) {
            clearTimeout(resTimer);
            lockReservationTimers.delete(message.elementId);
        }

        const wasReleasing = releasingLocks.delete(message.elementId);
        if (wasReleasing) {
            if (pendingTextEditElementId === message.elementId) {
                ensureCollaborativeLocks([message.elementId]);
            }
            if (
                pendingPointerGesture &&
                pendingPointerGesture.elementIds.includes(message.elementId)
            ) {
                ensureCollaborativeLocks([message.elementId]);
            }
            if (
                pendingHistoryOperation &&
                pendingHistoryOperation.affectedIds.includes(message.elementId)
            ) {
                ensureCollaborativeLocks([message.elementId]);
            }
            if (
                pendingDeleteOperation &&
                pendingDeleteOperation.selectedIds.includes(message.elementId)
            ) {
                ensureCollaborativeLocks([message.elementId]);
            }
        }

    } else if (message.action === "DENIED") {

        if (message.clientId === cursorId) {
            console.warn("[DRAG DEBUG] Lock response DENIED", {
                elementId: message.elementId,
                granted: false
            });

            pendingLockRequests.delete(message.elementId);
            deniedLockRequests.add(message.elementId);
            releaseAfterGrant.delete(message.elementId);

            if (pendingTextEditElementId === message.elementId) {
                console.warn(
                    "[Lock] Lock request denied for element:",
                    message.elementId
                );
                showCollaborationNotice(
                    "Cannot edit: another collaborator currently owns this element."
                );
                pendingTextEditElementId = null;
            }

            if (
                pendingPointerGesture &&
                pendingPointerGesture.elementIds.includes(message.elementId)
            ) {
                abortPendingPointerGesture(
                    `Cannot ${pendingPointerGesture.actionLabel}: another collaborator currently owns an affected element.`
                );
            }

            if (
                pendingHistoryOperation &&
                pendingHistoryOperation.affectedIds.includes(message.elementId)
            ) {
                const actionLabel = pendingHistoryOperation.action === 'undo' ? 'undo' : 'redo';
                abortPendingHistoryOperation(
                    `Cannot ${actionLabel}: another collaborator currently owns an affected element.`
                );
            }

            if (
                pendingDeleteOperation &&
                pendingDeleteOperation.selectedIds.includes(message.elementId)
            ) {
                abortPendingDeleteOperation(
                    "Cannot delete: another collaborator currently owns an affected element."
                );
            }

            console.warn(
                "[Lock] Another collaborator already owns this shape:",
                message.elementId
            );
        }
    }

    notify();
},
(sessionInfo) => {
    if (sessionInfo?.clientId) {
        // Always reset local lock maps across WS connect/reconnects so pre-disconnect locks never linger.
        resetCollaborationLockState();
        cursorId = sessionInfo.clientId;
    }
    if (sessionInfo?.username) {
        currentUserName = sessionInfo.username;
    }
},
(authErr) => {
    collaborativeLocks.clear();
    remoteCursors.forEach(el => el.remove());
    remoteCursors.clear();
    remoteSelections.clear();
    resetCollaborationPresenceUI();
    showCollaborationNotice(authErr?.message || "Room authorization failed.");
    if (authErr?.sessionExpired || authErr?.status === 401) {
        showAuthModal(authErr?.message || "Please sign in again.");
    } else if (authErr?.evicted || authErr?.status === 403) {
        handleRoomAccessRevoked(authErr?.message || "You no longer have access to this room.");
    }
},
{
    onMembershipChanged: (membershipEvent) => {
        applyRoomMembershipEvent(membershipEvent);
    },
    onStompPermissionError: async ({ roomId }) => {
        applyCollaborationRole("VIEWER");
        showCollaborationNotice("Read-only mode: your room role is VIEWER.");
        try {
            const refreshedRoom = await refreshCurrentRoomDetails(roomId);
            if (refreshedRoom && connectSeq === latestRoomConnectSeq) {
                await connectAuthorizedRoom(roomId);
            }
        } catch (err) {
            if (err?.status === 401 || err?.sessionExpired) {
                showAuthModal(err?.message || "Please sign in again.");
            } else {
                handleRoomAccessRevoked(err?.message || "You no longer have access to this room.");
            }
        }
    }
}
);
}



// Listen for local state changes.
subscribe((state) => {

    const currentElements = JSON.stringify(state.elements);

// Get currently selected element IDs.
const selectedIds = Object.keys(state.selectedElementIds).sort();

const currentSelectedElementIds = JSON.stringify(selectedIds);

// Check both types of changes independently.
const elementsChanged = currentElements !== previousElements;

const selectionChanged =
    currentSelectedElementIds !== previousSelectedElementIds;

// Nothing changed.
if (!elementsChanged && !selectionChanged) {
    return;
}

// Don't send updates received from another collaborator.
if (isApplyingRemoteUpdate) {
    previousElements = currentElements;
    previousSelectedElementIds = currentSelectedElementIds;
    return;
}

// Send selection changes independently.
if (selectionChanged) {

    previousSelectedElementIds = currentSelectedElementIds;

    sendSelectionUpdate(
        currentUserName,
        cursorId,
        selectedIds
    );
}

// If only selection changed, drawing synchronization isn't needed.
if (!elementsChanged) {
    return;
}

if (state.isReadOnly) {
    previousElements = currentElements;
    return;
}

    // Get the elements before this change.
    const oldElements = previousElements
        ? JSON.parse(previousElements)
        : [];

    // Don't send changes received from another user.
    if (isApplyingRemoteUpdate) {
        previousElements = currentElements;
        return;
    }

    // Create a map of previously existing elements.
    const previousMap = new Map(
        oldElements
            .filter(el => el && el.id)
            .map(el => [el.id, el])
    );

    const currentIds = new Set();

    // 1. Detect newly created and modified elements.
    for (const element of state.elements) {

        if (!element || !element.id) continue;

        currentIds.add(element.id);

        const previous = previousMap.get(element.id);

        const lastDeletionVersion =
            knownDeletionVersions.get(element.id) || 0;

        // Ensure Undo/Redo never sends an older element version than either previous or known deletion.
        if (previous && JSON.stringify(previous) !== JSON.stringify(element)) {
            const minVersion = Math.max(
                Number(previous.version || 0),
                lastDeletionVersion
            ) + 1;
            if (Number(element.version || 0) < minVersion) {
                element.version = minVersion;
            }
        }

        // Handle an element restored through Undo/Redo after deletion.
        if (
            !previous &&
            lastDeletionVersion >= Number(element.version || 0)
        ) {
            element.version = lastDeletionVersion + 1;
        }

        const hasChanged =
            !previous ||
            JSON.stringify(previous) !== JSON.stringify(element);

        if (hasChanged) {

            // This element is active again.
            pendingDeletions.delete(element.id);

            pendingUpserts.set(
                element.id,
                JSON.parse(JSON.stringify(element))
            );
        }
    }

    // 2. Detect deleted elements.
    for (const [elementId, previous] of previousMap) {

        if (!currentIds.has(elementId)) {

            const previousVersion = Number(previous.version || 1);

            const lastDeletionVersion =
                knownDeletionVersions.get(elementId) || 0;

            const deletionVersion = Math.max(
                previousVersion + 1,
                lastDeletionVersion + 1
            );

            // Remember the deletion version.
            knownDeletionVersions.set(elementId, deletionVersion);

            // Remove any pending update for this element.
            pendingUpserts.delete(elementId);

            // Store its deletion version.
            pendingDeletions.set(elementId, deletionVersion);
        }
    }

    // Update our comparison snapshot.
    previousElements = JSON.stringify(state.elements);

    // 3. Batch changes using the existing 100 ms timer.
    if (syncTimer !== null) {
        return;
    }

    syncTimer = setTimeout(() => {

        syncTimer = null;

        const upserts = Array.from(pendingUpserts.values());

        const deletions = Object.fromEntries(pendingDeletions);

        pendingUpserts.clear();
        pendingDeletions.clear();

        if (upserts.length > 0 || Object.keys(deletions).length > 0) {
            if (getState().isReadOnly) {
                return;
            }
            lastDrawingDeltaSentAt = Date.now();
            sendDrawingDelta(
                currentUserName,
                upserts,
                deletions
            );
        }

    }, 100);

});

initCollaborationAccess({
    onUserChanged: (user) => {
        if (user?.username) {
            currentUserName = user.username;
        }
    },
    onRoleChanged: (role, _roomSummary, previousRole) => {
        applyCollaborationRole(role, previousRole);
    },
    onConnectRoom: async (authorizedRoomId, user, roomSummary) => {
        if (user?.username) {
            currentUserName = user.username;
        }
        applyCollaborationRole(roomSummary?.role || null, null);
        await connectAuthorizedRoom(authorizedRoomId);
    },
    onDisconnectRoom: async () => {
        applyCollaborationRole(null, null);
        await disconnectDrawingRoom().catch(() => {});
        resetCollaborationLockState();
        remoteCursors.forEach(el => el.remove());
        remoteCursors.clear();
        remoteSelections.clear();
        resetCollaborationPresenceUI();
        currentUserName = "Guest";
    }
});

// Close initializeApp().

}
// Wait for the DOM to be ready before initializing.
if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', initializeApp);
} else {
    initializeApp();
}
