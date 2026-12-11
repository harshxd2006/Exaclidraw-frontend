// ============================================================================
// Inline Text Editor UI Module
// Manages the floating HTML textarea overlay for inline text creation & editing.
// References Excalidraw's TextEditor overlay in packages/excalidraw/components/TextEditor.tsx
// ============================================================================

import { getState, addElement, updateElement, setSelectedElementIds, recordSnapshot, notify } from '../../core/state.js';
import { createElement } from '../../core/element-factory.js';
import { canvasElements } from '../../core/viewport.js';
import { getFontString, measureText } from '../drawing/text.js';
import { getLineMidpoint } from '../drawing/label-renderer.js';
import { onShapeCommitted } from '../tools/tool-manager.js';

// Holds a reference to the active textarea DOM element while editing.
let activeTextarea = null;

// Runs when the active text editor commits or cancels.
let activeEditorCloseCallback = null;

// Holds configuration metadata for the element currently being edited.
let activeEditConfig = null;

// Flag to prevent double-commit when blur triggers while programmatically destroying.
let isCommitting = false;

// Captures outside presses before the canvas begins its next gesture, ensuring
// that clicking away always finishes the current text edit.
let activeOutsidePointerHandler = null;

function removeOutsidePointerHandler() {
  if (activeOutsidePointerHandler) {
    document.removeEventListener('pointerdown', activeOutsidePointerHandler, true);
    activeOutsidePointerHandler = null;
  }
}

// Returns true if the user is currently editing text inside the inline editor.
export function isEditingText() {
  return activeTextarea !== null;
}

// Returns the ID of the element currently being edited (if editing an existing element).
export function getEditingElementId() {
  return activeEditConfig && activeEditConfig.existingElement ? activeEditConfig.existingElement.id : null;
}

// Automatically recalculates and applies width and height to the active textarea.
// The transparent textarea is sized to match the rendered text, with padding added for line labels.
function autoResizeEditor(textarea, fontSize, fontFamily, lineHeight, zoom, isLineLabel = false) {
  // Use a trailing space if value ends with newline so height expands immediately.
  let text = textarea.value;
  if (!text) {
    text = ' ';
  } else if (text.endsWith('\n')) {
    text += ' ';
  }

  const measured = measureText(text, fontSize, fontFamily, lineHeight);
  const scaledWidth  = measured.width  * zoom;
  const scaledHeight = measured.height * zoom;
  const lineH = Math.ceil(fontSize * lineHeight * zoom);

  let contentWidth = Math.max(Math.ceil(scaledWidth), Math.ceil(fontSize * zoom * 0.6));
  let contentHeight = Math.max(Math.ceil(scaledHeight), lineH);

  if (isLineLabel) {
    // Add pill padding for line and arrow labels
    const padX = Math.round(16 * zoom);
    const padY = Math.round(4 * zoom);
    contentWidth += padX;
    contentHeight += padY;
  }

  textarea.style.width = `${contentWidth}px`;
  textarea.style.height = `${contentHeight}px`;
}

// Spawns the inline text editor at the given scene position or over an existing element.
export function startTextEditor({
  sceneX = 0,
  sceneY = 0,
  existingElement = null,
  onClose = null
}) {
  const initialState = getState();
  if (initialState.isReadOnly) {
    return;
  }

  // If an editor is already open, commit it before starting a new one.
  if (isEditingText()) {
    commitTextEditor();
  }

  const state = getState();
  const container = canvasElements.container;
  if (!container) {
    return;
  }

  // Store the callback to release collaborative locks when editing ends.
  activeEditorCloseCallback = onClose;

  // Determine if we are editing a line/arrow label vs. a text element.
  const isEditingExisting = existingElement !== null;
  const isLineLabel = isEditingExisting && (existingElement.type === 'line' || existingElement.type === 'arrow');

  // Determine editing properties (either from the existing element or state defaults).
  const initialText = isLineLabel
    ? (existingElement.label || '')
    : (isEditingExisting ? (existingElement.text || '') : '');

  // Calculate coordinates and horizontal anchor point:
  let initialX, initialY;
  let anchorX;

  if (isLineLabel) {
    const mid = getLineMidpoint(existingElement);
    initialX = mid.x;
    initialY = mid.y;
    anchorX = mid.x;
  } else if (isEditingExisting) {
    initialX = existingElement.x;
    initialY = existingElement.y;
    const align = existingElement.textAlign || 'left';
    if (align === 'center') {
      anchorX = existingElement.x + existingElement.width / 2;
    } else if (align === 'right') {
      anchorX = existingElement.x + existingElement.width;
    } else {
      anchorX = existingElement.x;
    }
  } else {
    // New text element: sceneX is the clicked anchor
    initialX = sceneX;
    initialY = sceneY;
    anchorX = sceneX;
  }

  const fontSize    = isLineLabel ? (existingElement.labelFontSize || 14)
                    : isEditingExisting ? (existingElement.fontSize || 20)
                    : (state.elementProperties.fontSize || 20);
  const fontFamily  = isLineLabel ? 2
                    : isEditingExisting ? (existingElement.fontFamily || 1)
                    : (state.elementProperties.fontFamily || 1);
  const lineHeight  = isLineLabel ? 1.25
                    : isEditingExisting ? (existingElement.lineHeight || 1.25)
                    : (state.elementProperties.lineHeight || 1.25);
  const textAlign   = isLineLabel ? 'center'
                    : isEditingExisting ? (existingElement.textAlign || 'left')
                    : (state.elementProperties.textAlign || 'left');
  const opacity     = isEditingExisting
                    ? (existingElement.opacity !== undefined ? existingElement.opacity : 100)
                    : (state.elementProperties.opacity !== undefined ? state.elementProperties.opacity : 100);

  const strokeColor = isLineLabel
                    ? (existingElement.labelColor || existingElement.strokeColor || '#1e1e24')
                    : isEditingExisting
                    ? (existingElement.strokeColor || '#1e1e24')
                    : (state.elementProperties.strokeColor || '#1e1e24');

  // Display color on textarea overlay (ensure readability in dark mode without corrupting element's original color)
  const isDarkTheme = document.documentElement.dataset.theme === 'dark';
  let displayColor = strokeColor;
  if (isDarkTheme && strokeColor.toLowerCase() === '#1e1e24') {
    displayColor = '#eceae5';
  }

  activeEditConfig = {
    sceneX: initialX,
    sceneY: initialY,
    anchorX,
    fontSize,
    fontFamily,
    lineHeight,
    textAlign,
    strokeColor,
    opacity,
    existingElement,
    isLineLabel
  };

  // Convert scene coordinates to canvas container pixel positions.
  const zoom = state.viewport.zoom;
  const canvasPixelX = ((isLineLabel ? initialX : anchorX) + state.viewport.scrollX) * zoom;
  const canvasPixelY = (initialY + state.viewport.scrollY) * zoom;

  // Create the textarea overlay element.
  const textarea = document.createElement('textarea');
  textarea.className = isLineLabel ? 'canvas-text-editor canvas-text-editor-label' : 'canvas-text-editor';
  textarea.value = initialText;
  textarea.spellcheck = false;
  textarea.autocomplete = 'off';
  textarea.autocapitalize = 'off';
  textarea.setAttribute('autocorrect', 'off');
  textarea.setAttribute('data-gramm', 'false');
  textarea.setAttribute('data-gramm_editor', 'false');
  textarea.setAttribute('data-enable-grammarly', 'false');
  textarea.wrap = 'off';

  // Apply visual styling matching the target element and current viewport zoom.
  const scaledFontSize = Math.round(fontSize * zoom);
  textarea.style.left = `${canvasPixelX}px`;
  textarea.style.top = `${canvasPixelY}px`;
  textarea.style.font = getFontString(scaledFontSize, fontFamily);
  textarea.style.lineHeight = `${lineHeight}`;
  textarea.style.color = displayColor;
  textarea.style.opacity = `${opacity / 100}`;
  textarea.style.textAlign = textAlign;

  if (isLineLabel) {
    textarea.style.transformOrigin = 'center center';
    textarea.style.transform = 'translate(-50%, -50%)';
    textarea.style.padding = `${Math.round(2 * zoom)}px ${Math.round(8 * zoom)}px`;
  } else {
    if (textAlign === 'center') {
      textarea.style.transformOrigin = 'top center';
      textarea.style.transform = 'translateX(-50%)';
    } else if (textAlign === 'right') {
      textarea.style.transformOrigin = 'top right';
      textarea.style.transform = 'translateX(-100%)';
    } else {
      textarea.style.transformOrigin = 'top left';
      textarea.style.transform = '';
    }
  }

  // Initial sizing.
  autoResizeEditor(textarea, fontSize, fontFamily, lineHeight, zoom, isLineLabel);

  // Resize automatically as the user types.
  textarea.addEventListener('input', () => {
    autoResizeEditor(textarea, fontSize, fontFamily, lineHeight, zoom, isLineLabel);
  });



  // Handle hotkeys: Escape to cancel, Ctrl+Enter or Cmd+Enter to commit immediately.
  // For line labels, plain Enter also commits.
  textarea.addEventListener('keydown', event => {
    if (event.key === 'Escape') {
      event.preventDefault();
      cancelTextEditor();
    } else if (event.key === 'Enter') {
      if (event.ctrlKey || event.metaKey) {
        event.preventDefault();
        commitTextEditor();
      } else if (isLineLabel && !event.shiftKey) {
        // Plain enter commits single-line label
        event.preventDefault();
        commitTextEditor();
      }
    }
  });

  // Commit and close when clicking anywhere outside the editor.
  textarea.addEventListener('blur', () => {
    commitTextEditor();
  });

  // Append to container and capture focus.
  container.appendChild(textarea);
  activeTextarea = textarea;

  // A canvas click does not always transfer focus before its pointer handler
  // runs. Capture the press first so clicking anywhere outside writing commits.
  activeOutsidePointerHandler = event => {
    if (activeTextarea && !activeTextarea.contains(event.target)) {
      commitTextEditor();
    }
  };
  document.addEventListener('pointerdown', activeOutsidePointerHandler, true);

  // Select text if editing existing element; otherwise place caret at the end.
  setTimeout(() => {
    if (activeTextarea) {
      activeTextarea.focus();
      if (isEditingExisting) {
        activeTextarea.select();
      }
    }
  }, 10);
}

// Commits changes from the active textarea to the application state.
export function commitTextEditor() {
  if (!activeTextarea || isCommitting) {
    return;
  }
  if (getState().isReadOnly) {
    cancelTextEditor();
    return;
  }

  isCommitting = true;

  const textValue = activeTextarea.value;
  const trimmed = textValue.trim();
  const config = activeEditConfig;

  // If text is not empty, measure and persist the element.
  if (trimmed.length > 0 && config) {
    const measured = measureText(textValue, config.fontSize, config.fontFamily, config.lineHeight);

    if (config.existingElement) {
      // ── Line/Arrow label editing ──
      if (config.isLineLabel) {
        const prev = config.existingElement.label || '';
        if (prev !== textValue) {
          recordSnapshot(getState());
        }
        updateElement(config.existingElement.id, { label: textValue });
        setSelectedElementIds([config.existingElement.id]);
      } else {
        // ── Regular text element editing ──
        let elementX = config.anchorX !== undefined ? config.anchorX : config.sceneX;
        if (config.textAlign === 'center') {
          elementX = config.anchorX - measured.width / 2;
        } else if (config.textAlign === 'right') {
          elementX = config.anchorX - measured.width;
        }

        const el = config.existingElement;
        if (el.text !== textValue || el.x !== elementX || el.width !== measured.width || el.height !== measured.height) {
          recordSnapshot(getState());
        }

        updateElement(config.existingElement.id, {
          text: textValue,
          x: elementX,
          width: measured.width,
          height: measured.height,
          strokeColor: config.strokeColor,
          opacity: config.opacity !== undefined ? config.opacity : 100,
          isDeleted: false
        });
        setSelectedElementIds([config.existingElement.id]);
      }
    } else {
      // ── Create and commit a new text element ──
      let elementX = config.anchorX !== undefined ? config.anchorX : config.sceneX;
      if (config.textAlign === 'center') {
        elementX = config.anchorX - measured.width / 2;
      } else if (config.textAlign === 'right') {
        elementX = config.anchorX - measured.width;
      }

      const newElement = createElement('text', {
        x: elementX,
        y: config.sceneY,
        width: measured.width,
        height: measured.height,
        text: textValue,
        fontSize: config.fontSize,
        fontFamily: config.fontFamily,
        lineHeight: config.lineHeight,
        textAlign: config.textAlign,
        strokeColor: config.strokeColor,
        opacity: config.opacity !== undefined ? config.opacity : 100
      });

      addElement(newElement);
      setSelectedElementIds([newElement.id]);

      // Switch back to selection mode unless tool locking is active.
      onShapeCommitted();
    }
  } else if (config && config.existingElement) {
    // If an existing text element was edited to be completely blank, mark it deleted.
    // For line labels, just clear the label (don't delete the line).
    if (config.isLineLabel) {
      if (config.existingElement.label) {
        recordSnapshot(getState());
        updateElement(config.existingElement.id, { label: '' });
      }
    } else {
      recordSnapshot(getState());
      updateElement(config.existingElement.id, { isDeleted: true });
      setSelectedElementIds([]);
    }
  } else if (!config || !config.existingElement) {
    // Brand new text editor abandoned while empty: switch back to selection
    onShapeCommitted();
  }

  // Clear editor state before DOM removal so synchronous blur events cannot double-commit or leave isEditingText() stuck.
  const textarea = activeTextarea;
  const closeCallback = activeEditorCloseCallback;
  activeTextarea = null;
  activeEditConfig = null;
  activeEditorCloseCallback = null;

  removeOutsidePointerHandler();
  try {
    if (textarea.parentNode) {
      textarea.parentNode.removeChild(textarea);
    }
  } finally {
    isCommitting = false;
  }

  // Trigger a repaint now that getEditingElementId() returns null so the static canvas renders the committed text.
  notify();

  // Notify main.js that text editing has finished.
  if (typeof closeCallback === 'function') {
    closeCallback();
  }
}

// Cancels the current editing session without saving changes.
export function cancelTextEditor() {
  if (!activeTextarea || isCommitting) {
    return;
  }

  isCommitting = true;

  // Track whether we were creating a new element (not editing existing) before cleanup.
  const wasNewElement = activeEditConfig && !activeEditConfig.existingElement;
  const textarea = activeTextarea;
  const closeCallback = activeEditorCloseCallback;

  // Clear state before removing DOM node so blur cannot re-enter commitTextEditor() and throw NotFoundError.
  activeTextarea = null;
  activeEditConfig = null;
  activeEditorCloseCallback = null;

  removeOutsidePointerHandler();
  try {
    if (textarea.parentNode) {
      textarea.parentNode.removeChild(textarea);
    }
  } finally {
    isCommitting = false;
  }

  // Trigger a repaint now that getEditingElementId() returns null so the static canvas renders the original text.
  notify();

  // Notify main.js that text editing has finished.
  if (typeof closeCallback === 'function') {
    closeCallback();
  }

  // If cancelling a brand-new text element (not editing existing), switch back to selection.
  if (wasNewElement) {
    onShapeCommitted();
  }
}
