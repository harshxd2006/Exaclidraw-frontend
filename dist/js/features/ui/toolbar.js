// ============================================================================
// Toolbar UI Controller Module
// Binds toolbar DOM buttons to the tool manager and updates active button styles.
// ============================================================================

import { READ_ONLY_ALLOWED_TOOLS, setTool, toggleLock } from '../tools/tool-manager.js';
import { getState, subscribe } from '../../core/state.js';

// Updates the visual active/locked/read-only states of all toolbar buttons.
export function updateToolbarUI(state) {
  const toolbarContainer = document.getElementById('toolbar-container');
  if (!toolbarContainer) {
    return;
  }

  const buttons = toolbarContainer.querySelectorAll('.tool-btn');
  const activeToolType = state.activeTool.type;
  const isLocked = state.activeTool.locked;
  const isReadOnly = Boolean(state.isReadOnly);

  toolbarContainer.classList.toggle('is-read-only', isReadOnly);

  buttons.forEach(button => {
    const tool = button.dataset.tool;
    const isDisabledForViewer = isReadOnly && !READ_ONLY_ALLOWED_TOOLS.has(tool);
    button.disabled = isDisabledForViewer;
    button.classList.toggle('is-disabled', isDisabledForViewer);
    if (isDisabledForViewer) {
      button.setAttribute('aria-disabled', 'true');
    } else {
      button.removeAttribute('aria-disabled');
    }

    if (tool === 'lock') {
      button.classList.toggle('locked', !isReadOnly && Boolean(isLocked));
    } else {
      button.classList.toggle('active', tool === activeToolType);
    }
  });
}

// Handles click events on toolbar buttons.
function handleToolbarClick(event) {
  const button = event.target.closest('.tool-btn');
  if (!button || button.disabled) {
    return;
  }

  const tool = button.dataset.tool;
  if (!tool) {
    return;
  }

  if (tool === 'lock') {
    toggleLock();
  } else {
    setTool(tool);
  }
}

// Initializes the toolbar event listeners and syncs initial state.
export function initToolbarUI() {
  const toolbarContainer = document.getElementById('toolbar-container');
  if (!toolbarContainer) {
    console.error('[ToolbarUI] #toolbar-container element not found.');
    return;
  }

  // Attach click listener using event delegation.
  toolbarContainer.addEventListener('click', handleToolbarClick);

  // Subscribe to state changes to update active button styles automatically.
  subscribe(state => {
    updateToolbarUI(state);
  });

  // Apply initial state styling.
  updateToolbarUI(getState());

  console.log('[ToolbarUI] Toolbar UI listeners initialized.');
}
