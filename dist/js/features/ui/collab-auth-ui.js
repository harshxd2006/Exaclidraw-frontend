import {
    fetchCurrentUser,
    loginUser,
    logoutUser,
    registerUser,
    setAuthReadyPromise
} from "../api/auth-api.js";
import {
    acceptRoomInvite,
    addRoomMemberByUsername,
    createPrivateRoom,
    createRoomInvite,
    getRoomDetails,
    listMyRooms,
    listRoomInvites,
    listRoomMembers,
    removeRoomMember,
    revokeRoomInvite,
    updateRoomMemberRole
} from "../api/rooms-api.js";

let currentUser = null;
let currentRoom = null;
let callbacks = null;
let overlayEl = null;
let authBtnEl = null;
let roomBtnEl = null;
let roleBadgeEl = null;
let manageMembersBtnEl = null;
let activeModalMembershipHandler = null;

function ensureStyles() {
    if (document.getElementById("collab-auth-styles")) return;
    const style = document.createElement("style");
    style.id = "collab-auth-styles";
    style.textContent = `
      .collab-top-btn {
        display: inline-flex; align-items: center; gap: 6px;
        height: 34px; padding: 0 11px; border-radius: var(--radius-button, 6px);
        border: 1px solid var(--color-border, #e3dfd9);
        background: var(--color-bg-panel, #ffffff);
        color: var(--color-text-main, #1c1b19);
        font-family: var(--font-ui, system-ui, sans-serif);
        font-size: 12.5px; font-weight: 500; cursor: pointer;
        box-shadow: var(--shadow-panel, none);
        white-space: nowrap; flex-shrink: 0;
        transition: background-color 0.15s ease, border-color 0.15s ease, color 0.15s ease;
      }
      .collab-top-btn-truncate {
        display: inline-block; line-height: 32px;
        max-width: 165px; overflow: hidden; text-overflow: ellipsis;
      }
      .collab-top-btn:hover { background: var(--color-bg-button-hover, #e9e6e1); }
      .collab-top-btn-accent {
        border-color: var(--color-primary, #28745b);
        color: var(--color-primary, #28745b);
        background: var(--color-primary-light, rgba(40, 116, 91, 0.08));
      }
      .collab-top-btn-accent:hover {
        background: var(--color-primary, #28745b);
        color: var(--color-text-inverse, #ffffff);
      }
      .collab-modal-backdrop {
        position: fixed; inset: 0; z-index: 9999;
        background: rgba(15, 18, 22, 0.54); backdrop-filter: blur(2px);
        display: none; align-items: center; justify-content: center; padding: 16px;
      }
      .collab-modal-card {
        width: 100%; max-width: 540px; max-height: 88vh; overflow-y: auto;
        background: var(--color-bg-panel, #ffffff);
        color: var(--color-text-main, #1c1b19);
        border: 1px solid var(--color-border, #e3dfd9);
        border-radius: 12px; padding: 20px;
        box-shadow: var(--shadow-popup, 0 18px 48px rgba(0,0,0,0.22));
        font-family: var(--font-ui, system-ui, sans-serif);
      }
      .collab-modal-header {
        display: flex; align-items: center; justify-content: space-between;
        gap: 12px; margin-bottom: 14px;
      }
      .collab-modal-title { margin: 0; font-size: 18px; font-weight: 600; }
      .collab-close-btn {
        border: none; background: transparent; color: var(--color-text-secondary, #6b6760);
        font-size: 20px; cursor: pointer; line-height: 1; padding: 4px 8px; border-radius: 6px;
      }
      .collab-close-btn:hover { background: var(--color-bg-button, #f3f1ee); color: var(--color-text-main, #1c1b19); }
      .collab-field { display: flex; flex-direction: column; gap: 6px; margin-bottom: 12px; }
      .collab-field label { font-size: 12px; font-weight: 600; color: var(--color-text-secondary, #6b6760); }
      .collab-input, .collab-select {
        padding: 9px 11px; border-radius: var(--radius-button, 6px);
        border: 1px solid var(--color-border-strong, #cec9c1);
        background: var(--color-bg-canvas, #fafaf8);
        color: var(--color-text-main, #1c1b19); font-size: 13px;
      }
      .collab-btn-row { display: flex; gap: 8px; flex-wrap: wrap; align-items: center; margin-top: 8px; }
      .collab-btn-primary {
        padding: 8px 14px; border-radius: var(--radius-button, 6px); border: none;
        background: var(--color-primary, #28745b); color: var(--color-text-inverse, #ffffff);
        font-weight: 600; font-size: 13px; cursor: pointer;
      }
      .collab-btn-primary:hover:not(:disabled) { background: var(--color-primary-hover, #205d49); }
      .collab-btn-primary:disabled, .collab-btn-secondary:disabled, .collab-btn-danger:disabled {
        opacity: 0.55; cursor: not-allowed;
      }
      .collab-btn-secondary {
        padding: 8px 12px; border-radius: var(--radius-button, 6px);
        border: 1px solid var(--color-border-strong, #cec9c1);
        background: var(--color-bg-button, #f3f1ee);
        color: var(--color-text-main, #1c1b19);
        font-weight: 500; font-size: 13px; cursor: pointer;
      }
      .collab-btn-secondary:hover:not(:disabled) { background: var(--color-bg-button-hover, #e9e6e1); }
      .collab-btn-danger {
        padding: 6px 11px; border-radius: var(--radius-button, 6px);
        border: 1px solid rgba(192, 57, 43, 0.35);
        background: rgba(192, 57, 43, 0.10);
        color: var(--color-error, #c0392b);
        font-weight: 600; font-size: 12px; cursor: pointer;
      }
      .collab-btn-danger:hover:not(:disabled) {
        background: var(--color-error, #c0392b); color: #ffffff;
      }
      .collab-error {
        margin: 8px 0; padding: 9px 11px; border-radius: var(--radius-button, 6px);
        background: rgba(192, 57, 43, 0.12); color: var(--color-error, #c0392b); font-size: 13px;
      }
      .collab-info {
        margin: 8px 0; padding: 9px 11px; border-radius: var(--radius-button, 6px);
        background: var(--color-primary-light, rgba(40, 116, 91, 0.1));
        color: var(--color-primary, #28745b); font-size: 13px; word-break: break-all;
      }
      .collab-confirm-box {
        margin: 10px 0; padding: 11px 12px; border-radius: var(--radius-panel, 8px);
        border: 1px solid rgba(192, 57, 43, 0.35);
        background: rgba(192, 57, 43, 0.08); font-size: 13px;
      }
      .collab-section {
        border-top: 1px solid var(--color-border-subtle, #edeae5);
        margin-top: 14px; padding-top: 14px;
      }
      .collab-room-item {
        display: flex; align-items: center; justify-content: space-between; gap: 10px;
        padding: 9px 11px; border: 1px solid var(--color-border, #e3dfd9);
        border-radius: var(--radius-panel, 8px); margin-bottom: 8px;
        background: var(--color-bg-canvas, #fafaf8);
      }
      .collab-room-meta { display: flex; flex-direction: column; gap: 2px; font-size: 13px; }
      .collab-room-role { font-size: 11px; color: var(--color-text-secondary, #6b6760); }
      .collab-table-wrap { width: 100%; overflow-x: auto; margin-top: 10px; }
      .collab-members-table {
        width: 100%; border-collapse: collapse; font-size: 13px;
      }
      .collab-members-table th {
        text-align: left; padding: 8px 10px; font-size: 11px; text-transform: uppercase;
        letter-spacing: 0.04em; color: var(--color-text-secondary, #6b6760);
        border-bottom: 1px solid var(--color-border, #e3dfd9);
      }
      .collab-members-table td {
        padding: 9px 10px; border-bottom: 1px solid var(--color-border-subtle, #edeae5);
        vertical-align: middle;
      }
      .collab-role-badge {
        display: inline-block; padding: 3px 8px; border-radius: var(--radius-pill, 999px);
        font-size: 11px; font-weight: 600; letter-spacing: 0.03em;
        background: var(--color-bg-button, #f3f1ee); color: var(--color-text-main, #1c1b19);
      }
      .collab-role-badge.role-owner {
        background: var(--color-primary-light, rgba(40, 116, 91, 0.14));
        color: var(--color-primary, #28745b);
      }
      .collab-role-badge.role-viewer {
        background: rgba(217, 119, 6, 0.14);
        color: #b45309;
      }
      [data-theme="dark"] .collab-role-badge.role-viewer {
        background: rgba(251, 191, 36, 0.16);
        color: #fbbf24;
      }
      .collab-role-badge.status-active {
        background: var(--color-primary-light, rgba(40, 116, 91, 0.14));
        color: var(--color-primary, #28745b);
      }
      .collab-role-badge.status-revoked {
        background: rgba(192, 57, 43, 0.12);
        color: var(--color-error, #c0392b);
      }
      .collab-invite-item {
        display: flex; align-items: center; justify-content: space-between; gap: 10px;
        padding: 8px 10px; border: 1px solid var(--color-border, #e3dfd9);
        border-radius: var(--radius-panel, 8px); margin-top: 8px;
        background: var(--color-bg-canvas, #fafaf8); font-size: 12px;
      }
      .collab-invite-meta { display: flex; flex-direction: column; gap: 3px; min-width: 0; }
      .collab-muted { color: var(--color-text-secondary, #6b6760); font-size: 12px; }
      @media (max-width: 1200px) {
        .collab-top-btn-truncate { max-width: 130px; }
      }
      @media (max-width: 600px) {
        .collab-modal-card { padding: 15px; }
        .collab-top-btn { padding: 0 9px; font-size: 12px; }
        .collab-top-btn-truncate { max-width: 110px; }
      }
    `;
    document.head.appendChild(style);
}

function updateTopbarLabels() {
    if (authBtnEl) {
        const authLabel = currentUser ? `@${currentUser.username}` : "Sign in";
        authBtnEl.textContent = authLabel;
        authBtnEl.title = currentUser ? `Signed in as ${currentUser.username}` : "Sign in";
    }
    if (roomBtnEl) {
        const roomLabel = currentRoom ? `Room: ${currentRoom.name}` : "Rooms";
        roomBtnEl.textContent = roomLabel;
        roomBtnEl.title = currentRoom ? `Active room: ${currentRoom.name} (${currentRoom.role})` : "Open Private Rooms";
    }
    if (roleBadgeEl) {
        if (currentUser && currentRoom && currentRoom.role) {
            roleBadgeEl.style.display = "inline-flex";
            roleBadgeEl.textContent = `Role: ${currentRoom.role}`;
            roleBadgeEl.className = `collab-role-badge${currentRoom.role === "OWNER" ? " role-owner" : ""}${currentRoom.role === "VIEWER" ? " role-viewer" : ""}`;
            roleBadgeEl.title = currentRoom.role === "VIEWER"
                ? "Read-only access: you can view updates and pan/zoom, but cannot edit."
                : `Current room role: ${currentRoom.role}`;
        } else {
            roleBadgeEl.style.display = "none";
            roleBadgeEl.textContent = "";
        }
    }
    if (manageMembersBtnEl) {
        const isOwner = Boolean(currentUser && currentRoom && currentRoom.role === "OWNER");
        manageMembersBtnEl.style.display = isOwner ? "inline-flex" : "none";
    }
}

export function applyMembershipUpdateToState(userObj, roomObj, event) {
    if (!event || !roomObj || event.roomId !== roomObj.id) {
        return {
            nextRoom: roomObj,
            roleChanged: false,
            previousRole: roomObj?.role || null,
            currentRole: roomObj?.role || null,
            memberRemovedForCurrentUser: false
        };
    }

    if (userObj && event.userId === userObj.id) {
        if (event.action === "MEMBER_REMOVED") {
            return {
                nextRoom: null,
                roleChanged: false,
                previousRole: roomObj.role || null,
                currentRole: null,
                memberRemovedForCurrentUser: true
            };
        }
        if ((event.action === "ROLE_UPDATED" || event.action === "MEMBER_ADDED") && event.role) {
            const previousRole = roomObj.role || null;
            const roleChanged = event.role !== previousRole;
            return {
                nextRoom: { ...roomObj, role: event.role },
                roleChanged,
                previousRole,
                currentRole: event.role,
                memberRemovedForCurrentUser: false
            };
        }
    }

    return {
        nextRoom: roomObj,
        roleChanged: false,
        previousRole: roomObj.role || null,
        currentRole: roomObj.role || null,
        memberRemovedForCurrentUser: false
    };
}

function mergeMemberListFromEvent(members, event) {
    if (!Array.isArray(members) || !event || !event.userId) {
        return members;
    }
    if (event.action === "MEMBER_REMOVED") {
        return members.filter(m => m.userId !== event.userId);
    }
    const idx = members.findIndex(m => m.userId === event.userId);
    if (idx >= 0) {
        const next = [...members];
        next[idx] = {
            ...next[idx],
            username: event.username || next[idx].username,
            role: event.role || next[idx].role
        };
        return next;
    }
    if (event.action === "MEMBER_ADDED" && event.role) {
        return [
            ...members,
            {
                userId: event.userId,
                username: event.username || "Member",
                role: event.role
            }
        ];
    }
    return members;
}

export function applyRoomMembershipEvent(event) {
    const result = applyMembershipUpdateToState(currentUser, currentRoom, event);

    if (result.memberRemovedForCurrentUser) {
        handleRoomAccessRevoked("You were removed from this room.");
        return result;
    }

    if (result.roleChanged) {
        currentRoom = result.nextRoom;
        updateTopbarLabels();
        if (callbacks?.onRoleChanged) {
            callbacks.onRoleChanged(result.currentRole, currentRoom, result.previousRole);
        }
    }

    if (typeof activeModalMembershipHandler === "function") {
        activeModalMembershipHandler(event);
    }

    return result;
}

export async function refreshCurrentRoomDetails(roomId) {
    const room = await getRoomDetails(roomId);
    if (room) {
        const previousRole = currentRoom?.role || null;
        currentRoom = room;
        updateTopbarLabels();
        if (callbacks?.onRoleChanged) {
            callbacks.onRoleChanged(room.role, room, previousRole);
        }
    }
    return room;
}

function closeModal() {
    activeModalMembershipHandler = null;
    if (overlayEl) {
        overlayEl.style.display = "none";
        overlayEl.replaceChildren();
    }
}

function openModal(buildFn) {
    activeModalMembershipHandler = null;
    ensureStyles();
    if (!overlayEl) {
        overlayEl = document.createElement("div");
        overlayEl.className = "collab-modal-backdrop";
        overlayEl.addEventListener("click", (e) => {
            if (e.target === overlayEl && currentUser) {
                closeModal();
            }
        });
        document.body.appendChild(overlayEl);
    }
    const card = document.createElement("div");
    card.className = "collab-modal-card";
    buildFn(card);
    overlayEl.replaceChildren(card);
    overlayEl.style.display = "flex";
}

function setRoomUrlParam(roomId) {
    const url = new URL(window.location.href);
    if (roomId) {
        url.searchParams.set("room", roomId);
    } else {
        url.searchParams.delete("room");
    }
    url.searchParams.delete("invite");
    window.history.replaceState({}, "", url.toString());
}

export function buildInviteUrl(baseHref, roomId, token) {
    if (!roomId || typeof roomId !== "string" || !roomId.trim()) {
        throw new Error("Missing room ID for invitation link.");
    }
    if (!token || typeof token !== "string" || !token.trim()) {
        throw new Error("Server response did not include an invitation token.");
    }
    const url = new URL(baseHref);
    url.search = "";
    url.hash = "";
    url.searchParams.set("room", roomId.trim());
    url.searchParams.set("invite", token.trim());
    return url.toString();
}

async function copyTextSafely(text, inputEl = null) {
    try {
        if (navigator.clipboard && typeof navigator.clipboard.writeText === "function") {
            await navigator.clipboard.writeText(text);
            return true;
        }
    } catch {
        // Fallback below when async clipboard permission/focus fails.
    }
    if (inputEl && typeof document !== "undefined" && typeof document.execCommand === "function") {
        try {
            inputEl.focus();
            inputEl.select();
            inputEl.setSelectionRange(0, text.length);
            return document.execCommand("copy");
        } catch {
            return false;
        }
    }
    return false;
}

async function activateRoom(roomSummary) {
    currentRoom = roomSummary;
    updateTopbarLabels();
    setRoomUrlParam(roomSummary.id);
    closeModal();
    if (callbacks?.onRoleChanged) {
        callbacks.onRoleChanged(roomSummary.role, roomSummary, null);
    }
    if (callbacks?.onConnectRoom) {
        await callbacks.onConnectRoom(roomSummary.id, currentUser, roomSummary);
    }
}

export function handleRoomAccessRevoked(message = "You no longer have access to this room.") {
    currentRoom = null;
    setRoomUrlParam(null);
    updateTopbarLabels();
    if (callbacks?.onRoleChanged) {
        callbacks.onRoleChanged(null, null, null);
    }
    if (currentUser) {
        showRoomsModal(message);
    } else {
        showAuthModal(message);
    }
}

export function showAuthModal(initialNotice = "") {
    let mode = "login";

    openModal((card) => {
        const render = (errorMsg = initialNotice) => {
            card.replaceChildren();

            const header = document.createElement("div");
            header.className = "collab-modal-header";
            const title = document.createElement("h2");
            title.className = "collab-modal-title";
            title.textContent = mode === "login" ? "Sign in to ExaCollab" : "Create account";
            const closeBtn = document.createElement("button");
            closeBtn.type = "button";
            closeBtn.className = "collab-close-btn";
            closeBtn.textContent = "×";
            closeBtn.title = "Continue offline";
            closeBtn.addEventListener("click", closeModal);
            header.append(title, closeBtn);
            card.appendChild(header);

            if (errorMsg) {
                const err = document.createElement("div");
                err.className = "collab-error";
                err.textContent = errorMsg;
                card.appendChild(err);
            }

            const form = document.createElement("form");
            const userField = document.createElement("div");
            userField.className = "collab-field";
            const userLabel = document.createElement("label");
            userLabel.textContent = "Username (3–32 chars: letters, digits, _ . -)";
            const userInput = document.createElement("input");
            userInput.className = "collab-input";
            userInput.required = true;
            userInput.autocomplete = "username";
            userField.append(userLabel, userInput);

            const passField = document.createElement("div");
            passField.className = "collab-field";
            const passLabel = document.createElement("label");
            passLabel.textContent = "Password (min 8 characters)";
            const passInput = document.createElement("input");
            passInput.className = "collab-input";
            passInput.type = "password";
            passInput.required = true;
            passInput.minLength = 8;
            passInput.autocomplete = mode === "login" ? "current-password" : "new-password";
            passField.append(passLabel, passInput);

            const btnRow = document.createElement("div");
            btnRow.className = "collab-btn-row";

            const submitBtn = document.createElement("button");
            submitBtn.type = "submit";
            submitBtn.className = "collab-btn-primary";
            submitBtn.textContent = mode === "login" ? "Sign in" : "Register";

            const switchBtn = document.createElement("button");
            switchBtn.type = "button";
            switchBtn.className = "collab-btn-secondary";
            switchBtn.textContent = mode === "login" ? "Need an account? Register" : "Already have an account? Sign in";
            switchBtn.addEventListener("click", () => {
                mode = mode === "login" ? "register" : "login";
                render("");
            });

            const offlineBtn = document.createElement("button");
            offlineBtn.type = "button";
            offlineBtn.className = "collab-btn-secondary";
            offlineBtn.textContent = "Work offline";
            offlineBtn.addEventListener("click", closeModal);

            btnRow.append(submitBtn, switchBtn, offlineBtn);
            form.append(userField, passField, btnRow);

            form.addEventListener("submit", async (e) => {
                e.preventDefault();
                submitBtn.disabled = true;
                try {
                    const authFn = mode === "login" ? loginUser : registerUser;
                    const res = await authFn(userInput.value.trim(), passInput.value);
                    currentUser = res.user;
                    updateTopbarLabels();
                    if (callbacks?.onUserChanged) {
                        callbacks.onUserChanged(currentUser);
                    }
                    await handlePostAuthNavigation();
                } catch (err) {
                    render(err.message);
                } finally {
                    submitBtn.disabled = false;
                }
            });

            card.appendChild(form);
        };

        render();

        activeModalMembershipHandler = (event) => {
            if (!currentRoom || event?.roomId !== currentRoom.id) return;
            members = mergeMemberListFromEvent(members, event);
            if (currentUser && event.userId === currentUser.id && event.role) {
                rooms = rooms.map(r => r.id === event.roomId ? { ...r, role: event.role } : r);
            }
            const activeEl = document.activeElement;
            const isTypingInInput = activeEl && card.contains(activeEl) && activeEl.tagName === "INPUT";
            if (!isTypingInInput) {
                render();
            }
        };
    });
}

export async function showManageMembersModal() {
    if (!currentUser || !currentRoom) {
        return;
    }
    if (currentRoom.role !== "OWNER") {
        await showRoomsModal("Only room owners can manage room members.");
        return;
    }

    openModal(async (card) => {
        let members = [];
        let isBusy = false;
        let confirmTarget = null;
        let statusMessage = "";
        let errorMessage = "";

        const loadMembers = async () => {
            isBusy = true;
            render();
            try {
                members = await listRoomMembers(currentRoom.id);
                errorMessage = "";
            } catch (err) {
                errorMessage = err.message;
            } finally {
                isBusy = false;
                render();
            }
        };

        const render = () => {
            card.replaceChildren();

            const header = document.createElement("div");
            header.className = "collab-modal-header";
            const title = document.createElement("h2");
            title.className = "collab-modal-title";
            title.textContent = `Manage Members — ${currentRoom.name}`;
            const closeBtn = document.createElement("button");
            closeBtn.type = "button";
            closeBtn.className = "collab-close-btn";
            closeBtn.textContent = "×";
            closeBtn.addEventListener("click", closeModal);
            header.append(title, closeBtn);
            card.appendChild(header);

            if (errorMessage) {
                const err = document.createElement("div");
                err.className = "collab-error";
                err.textContent = errorMessage;
                card.appendChild(err);
            }
            if (statusMessage) {
                const info = document.createElement("div");
                info.className = "collab-info";
                info.textContent = statusMessage;
                card.appendChild(info);
            }

            if (confirmTarget) {
                const confirmBox = document.createElement("div");
                confirmBox.className = "collab-confirm-box";
                const msg = document.createElement("div");
                msg.textContent = `Remove ${confirmTarget.username} from "${currentRoom.name}"? They will lose access immediately.`;
                const confirmRow = document.createElement("div");
                confirmRow.className = "collab-btn-row";

                const confirmBtn = document.createElement("button");
                confirmBtn.type = "button";
                confirmBtn.className = "collab-btn-danger";
                confirmBtn.disabled = isBusy;
                confirmBtn.textContent = isBusy ? "Removing..." : "Confirm Remove";
                confirmBtn.addEventListener("click", async () => {
                    const target = confirmTarget;
                    isBusy = true;
                    statusMessage = "";
                    errorMessage = "";
                    render();
                    try {
                        await removeRoomMember(currentRoom.id, target.userId);
                        confirmTarget = null;
                        statusMessage = `Removed ${target.username} from the room.`;
                        members = await listRoomMembers(currentRoom.id);
                    } catch (err) {
                        errorMessage = err.message;
                    } finally {
                        isBusy = false;
                        render();
                    }
                });

                const cancelBtn = document.createElement("button");
                cancelBtn.type = "button";
                cancelBtn.className = "collab-btn-secondary";
                cancelBtn.disabled = isBusy;
                cancelBtn.textContent = "Cancel";
                cancelBtn.addEventListener("click", () => {
                    confirmTarget = null;
                    render();
                });

                confirmRow.append(confirmBtn, cancelBtn);
                confirmBox.append(msg, confirmRow);
                card.appendChild(confirmBox);
            }

            // Members table
            const tableWrap = document.createElement("div");
            tableWrap.className = "collab-table-wrap";

            if (isBusy && members.length === 0) {
                const loadingEl = document.createElement("p");
                loadingEl.className = "collab-muted";
                loadingEl.textContent = "Loading members...";
                tableWrap.appendChild(loadingEl);
            } else if (members.length === 0) {
                const emptyEl = document.createElement("p");
                emptyEl.className = "collab-muted";
                emptyEl.textContent = "No members found in this room.";
                tableWrap.appendChild(emptyEl);
            } else {
                const table = document.createElement("table");
                table.className = "collab-members-table";

                const thead = document.createElement("thead");
                const headRow = document.createElement("tr");
                for (const col of ["Member", "Role", "Action"]) {
                    const th = document.createElement("th");
                    th.textContent = col;
                    headRow.appendChild(th);
                }
                thead.appendChild(headRow);

                const tbody = document.createElement("tbody");
                const sortedMembers = [...members].sort((a, b) => {
                    if (a.role === "OWNER" && b.role !== "OWNER") return -1;
                    if (b.role === "OWNER" && a.role !== "OWNER") return 1;
                    return String(a.username).localeCompare(String(b.username));
                });

                for (const member of sortedMembers) {
                    const tr = document.createElement("tr");
                    const isOwnerMember = member.role === "OWNER";
                    const isSelf = member.userId === currentUser.id;

                    const memberTd = document.createElement("td");
                    memberTd.textContent = isSelf ? `${member.username} (you)` : member.username;

                    const roleTd = document.createElement("td");
                    if (isOwnerMember || isSelf) {
                        const badge = document.createElement("span");
                        badge.className = `collab-role-badge${isOwnerMember ? " role-owner" : ""}`;
                        badge.textContent = member.role;
                        roleTd.appendChild(badge);
                    } else {
                        const roleSelect = document.createElement("select");
                        roleSelect.className = "collab-select";
                        roleSelect.style.padding = "4px 8px";
                        roleSelect.disabled = isBusy;
                        roleSelect.setAttribute("aria-label", `Role for ${member.username}`);
                        for (const roleOpt of ["EDITOR", "VIEWER"]) {
                            const opt = document.createElement("option");
                            opt.value = roleOpt;
                            opt.textContent = roleOpt;
                            opt.selected = member.role === roleOpt;
                            roleSelect.appendChild(opt);
                        }
                        roleSelect.addEventListener("change", async () => {
                            const nextRole = roleSelect.value;
                            isBusy = true;
                            statusMessage = "";
                            errorMessage = "";
                            render();
                            try {
                                await updateRoomMemberRole(currentRoom.id, member.userId, nextRole);
                                statusMessage = `Updated ${member.username}'s role to ${nextRole}.`;
                                members = await listRoomMembers(currentRoom.id);
                            } catch (err) {
                                errorMessage = err.message;
                            } finally {
                                isBusy = false;
                                render();
                            }
                        });
                        roleTd.appendChild(roleSelect);
                    }

                    const actionTd = document.createElement("td");
                    if (isOwnerMember || isSelf) {
                        const dash = document.createElement("span");
                        dash.className = "collab-muted";
                        dash.textContent = "—";
                        actionTd.appendChild(dash);
                    } else {
                        const removeBtn = document.createElement("button");
                        removeBtn.type = "button";
                        removeBtn.className = "collab-btn-danger";
                        removeBtn.disabled = isBusy;
                        removeBtn.textContent = "Remove";
                        removeBtn.addEventListener("click", () => {
                            confirmTarget = member;
                            statusMessage = "";
                            errorMessage = "";
                            render();
                        });
                        actionTd.appendChild(removeBtn);
                    }

                    tr.append(memberTd, roleTd, actionTd);
                    tbody.appendChild(tr);
                }

                table.append(thead, tbody);
                tableWrap.appendChild(table);
            }

            card.appendChild(tableWrap);

            // Add member form
            const addSection = document.createElement("div");
            addSection.className = "collab-section";
            const addForm = document.createElement("form");
            const addLabel = document.createElement("label");
            addLabel.style.display = "block";
            addLabel.style.fontSize = "12px";
            addLabel.style.fontWeight = "600";
            addLabel.style.color = "var(--color-text-secondary, #6b6760)";
            addLabel.textContent = "Add Collaborator by Username";

            const addRow = document.createElement("div");
            addRow.className = "collab-btn-row";

            const usernameInput = document.createElement("input");
            usernameInput.className = "collab-input";
            usernameInput.style.flex = "1";
            usernameInput.placeholder = "Username";
            usernameInput.required = true;
            usernameInput.disabled = isBusy;

            const addRoleSelect = document.createElement("select");
            addRoleSelect.className = "collab-select";
            addRoleSelect.disabled = isBusy;
            for (const roleOpt of ["EDITOR", "VIEWER"]) {
                const opt = document.createElement("option");
                opt.value = roleOpt;
                opt.textContent = roleOpt;
                addRoleSelect.appendChild(opt);
            }

            const addBtn = document.createElement("button");
            addBtn.type = "submit";
            addBtn.className = "collab-btn-primary";
            addBtn.disabled = isBusy;
            addBtn.textContent = "Add";

            addRow.append(usernameInput, addRoleSelect, addBtn);
            addForm.append(addLabel, addRow);

            addForm.addEventListener("submit", async (e) => {
                e.preventDefault();
                const targetUsername = usernameInput.value.trim();
                if (!targetUsername) return;
                isBusy = true;
                confirmTarget = null;
                statusMessage = "";
                errorMessage = "";
                render();
                try {
                    const added = await addRoomMemberByUsername(currentRoom.id, targetUsername, addRoleSelect.value);
                    statusMessage = `Added ${added.username} as ${added.role}.`;
                    members = await listRoomMembers(currentRoom.id);
                } catch (err) {
                    errorMessage = err.message;
                } finally {
                    isBusy = false;
                    render();
                }
            });

            addSection.appendChild(addForm);
            card.appendChild(addSection);

            // Footer navigation
            const footer = document.createElement("div");
            footer.className = "collab-section collab-btn-row";
            const backBtn = document.createElement("button");
            backBtn.type = "button";
            backBtn.className = "collab-btn-secondary";
            backBtn.textContent = "Back to Rooms";
            backBtn.addEventListener("click", () => showRoomsModal());

            const refreshBtn = document.createElement("button");
            refreshBtn.type = "button";
            refreshBtn.className = "collab-btn-secondary";
            refreshBtn.disabled = isBusy;
            refreshBtn.textContent = isBusy ? "Refreshing..." : "Refresh";
            refreshBtn.addEventListener("click", loadMembers);

            footer.append(backBtn, refreshBtn);
            card.appendChild(footer);
        };

        await loadMembers();

        activeModalMembershipHandler = (event) => {
            if (!currentRoom || event?.roomId !== currentRoom.id) return;
            members = mergeMemberListFromEvent(members, event);
            if (confirmTarget && event.action === "MEMBER_REMOVED" && confirmTarget.userId === event.userId) {
                confirmTarget = null;
            }
            render();
        };
    });
}

export async function showRoomsModal(noticeMsg = "") {
    if (!currentUser) {
        showAuthModal("Please sign in to access private rooms.");
        return;
    }

    openModal(async (card) => {
        const renderLoading = () => {
            card.replaceChildren();
            const p = document.createElement("p");
            p.className = "collab-muted";
            p.textContent = "Loading rooms...";
            card.appendChild(p);
        };
        renderLoading();

        let rooms = [];
        let members = [];
        let invites = [];
        let confirmRevokeInvite = null;
        let latestInvite = null;
        let isInviteBusy = false;
        let loadError = noticeMsg;
        try {
            rooms = await listMyRooms();
            if (currentRoom) {
                const updatedActive = rooms.find(r => r.id === currentRoom.id);
                if (updatedActive) {
                    currentRoom = updatedActive;
                    updateTopbarLabels();
                    members = await listRoomMembers(currentRoom.id).catch(() => []);
                    if (currentRoom.role === "OWNER") {
                        invites = await listRoomInvites(currentRoom.id).catch(() => []);
                    }
                } else {
                    currentRoom = null;
                    updateTopbarLabels();
                }
            }
        } catch (err) {
            loadError = err.message;
        }

        const formatInviteDate = (iso) => {
            if (!iso) return "—";
            const d = new Date(iso);
            return Number.isNaN(d.getTime()) ? String(iso) : d.toLocaleString();
        };

        let draftRoomName = "";

        const render = (statusMsg = "", errMsg = loadError) => {
            card.replaceChildren();

            const header = document.createElement("div");
            header.className = "collab-modal-header";
            const title = document.createElement("h2");
            title.className = "collab-modal-title";
            title.textContent = `Private Rooms (@${currentUser.username})`;
            const closeBtn = document.createElement("button");
            closeBtn.type = "button";
            closeBtn.className = "collab-close-btn";
            closeBtn.textContent = "×";
            closeBtn.addEventListener("click", closeModal);
            header.append(title, closeBtn);
            card.appendChild(header);

            if (errMsg) {
                const err = document.createElement("div");
                err.className = "collab-error";
                err.textContent = errMsg;
                card.appendChild(err);
            }
            if (statusMsg) {
                const info = document.createElement("div");
                info.className = "collab-info";
                info.textContent = statusMsg;
                card.appendChild(info);
            }

            // Create room form
            const createForm = document.createElement("form");
            createForm.className = "collab-field";
            const nameLabel = document.createElement("label");
            nameLabel.textContent = "Create New Private Room";
            const createRow = document.createElement("div");
            createRow.className = "collab-btn-row";
            const nameInput = document.createElement("input");
            nameInput.className = "collab-input";
            nameInput.style.flex = "1";
            nameInput.placeholder = "Room name (e.g. Sprint Architecture)";
            nameInput.required = true;
            nameInput.value = draftRoomName;
            nameInput.addEventListener("input", () => {
                draftRoomName = nameInput.value;
            });
            const createBtn = document.createElement("button");
            createBtn.type = "submit";
            createBtn.className = "collab-btn-primary";
            createBtn.textContent = "Create";
            createRow.append(nameInput, createBtn);
            createForm.append(nameLabel, createRow);

            createForm.addEventListener("submit", async (e) => {
                e.preventDefault();
                createBtn.disabled = true;
                try {
                    const created = await createPrivateRoom(nameInput.value.trim());
                    await activateRoom(created);
                } catch (err) {
                    render("", err.message);
                } finally {
                    createBtn.disabled = false;
                }
            });
            card.appendChild(createForm);

            // Authorized rooms list
            const listSection = document.createElement("div");
            listSection.className = "collab-section";
            const listTitle = document.createElement("strong");
            listTitle.textContent = "Your Authorized Rooms";
            listSection.appendChild(listTitle);

            const listContainer = document.createElement("div");
            listContainer.style.marginTop = "8px";

            if (rooms.length === 0) {
                const empty = document.createElement("p");
                empty.className = "collab-muted";
                empty.textContent = "You are not a member of any rooms yet. Create one above or open an invite link.";
                listContainer.appendChild(empty);
            } else {
                for (const r of rooms) {
                    const row = document.createElement("div");
                    row.className = "collab-room-item";
                    const meta = document.createElement("div");
                    meta.className = "collab-room-meta";
                    const nameEl = document.createElement("span");
                    nameEl.textContent = r.name;
                    const roleEl = document.createElement("span");
                    roleEl.className = "collab-room-role";
                    roleEl.textContent = `Role: ${r.role}`;
                    meta.append(nameEl, roleEl);

                    const openBtn = document.createElement("button");
                    openBtn.type = "button";
                    openBtn.className = currentRoom?.id === r.id ? "collab-btn-secondary" : "collab-btn-primary";
                    openBtn.textContent = currentRoom?.id === r.id ? "Connected" : "Open";
                    openBtn.disabled = currentRoom?.id === r.id;
                    openBtn.addEventListener("click", () => activateRoom(r));

                    row.append(meta, openBtn);
                    listContainer.appendChild(row);
                }
            }
            listSection.appendChild(listContainer);
            card.appendChild(listSection);

            // Active room sharing & management
            if (currentRoom) {
                const shareSection = document.createElement("div");
                shareSection.className = "collab-section";
                const shareHeader = document.createElement("strong");
                shareHeader.textContent = `Active Room: ${currentRoom.name} (${currentRoom.role})`;
                shareSection.appendChild(shareHeader);

                if (currentRoom.role === "OWNER") {
                    const ownerActions = document.createElement("div");
                    ownerActions.className = "collab-btn-row";

                    const maxUsesSelect = document.createElement("select");
                    maxUsesSelect.className = "collab-select";
                    maxUsesSelect.setAttribute("aria-label", "Invite maximum uses");
                    maxUsesSelect.disabled = isInviteBusy;
                    for (const [val, label] of [["1", "1 use (Single-use)"], ["5", "5 uses"], ["10", "10 uses"]]) {
                        const opt = document.createElement("option");
                        opt.value = val;
                        opt.textContent = label;
                        maxUsesSelect.appendChild(opt);
                    }

                    const genInviteBtn = document.createElement("button");
                    genInviteBtn.type = "button";
                    genInviteBtn.id = "btn-generate-invite";
                    genInviteBtn.className = "collab-btn-primary";
                    genInviteBtn.disabled = isInviteBusy;
                    genInviteBtn.textContent = isInviteBusy ? "Working..." : "Generate Invite Link";
                    genInviteBtn.addEventListener("click", async () => {
                        const maxUses = Number(maxUsesSelect.value) || 1;
                        isInviteBusy = true;
                        confirmRevokeInvite = null;
                        genInviteBtn.disabled = true;
                        genInviteBtn.textContent = "Generating...";
                        try {
                            const invite = await createRoomInvite(currentRoom.id, 24, maxUses);
                            const inviteUrl = buildInviteUrl(
                                window.location.href,
                                invite?.roomId || currentRoom.id,
                                invite?.token
                            );
                            const copied = await copyTextSafely(inviteUrl);
                            latestInvite = {
                                url: inviteUrl,
                                maxUses: invite?.maxUses ?? maxUses
                            };
                            invites = await listRoomInvites(currentRoom.id).catch(() => invites);
                            isInviteBusy = false;
                            const usesText = latestInvite.maxUses === 1 ? "single-use" : `${latestInvite.maxUses} uses`;
                            const copyStatus = copied
                                ? `Invite link (${usesText}) copied to clipboard.`
                                : `Invite link (${usesText}) created. Click Copy Link below to copy it.`;
                            render(copyStatus, "");
                        } catch (err) {
                            isInviteBusy = false;
                            render("", err.message);
                        }
                    });

                    const manageBtn = document.createElement("button");
                    manageBtn.type = "button";
                    manageBtn.id = "btn-modal-manage-members";
                    manageBtn.className = "collab-btn-secondary";
                    manageBtn.textContent = `Manage Members (${members.length})`;
                    manageBtn.addEventListener("click", () => showManageMembersModal());

                    ownerActions.append(maxUsesSelect, genInviteBtn, manageBtn);
                    shareSection.appendChild(ownerActions);

                    if (latestInvite) {
                        const linkBox = document.createElement("div");
                        linkBox.className = "collab-btn-row";
                        linkBox.style.marginTop = "10px";

                        const linkInput = document.createElement("input");
                        linkInput.type = "text";
                        linkInput.readOnly = true;
                        linkInput.id = "generated-invite-url-input";
                        linkInput.className = "collab-input";
                        linkInput.style.flex = "1";
                        linkInput.value = latestInvite.url;
                        linkInput.setAttribute("aria-label", "Generated invitation link");
                        linkInput.addEventListener("click", () => linkInput.select());

                        const copyInviteBtn = document.createElement("button");
                        copyInviteBtn.type = "button";
                        copyInviteBtn.id = "btn-copy-invite-url";
                        copyInviteBtn.className = "collab-btn-secondary";
                        copyInviteBtn.textContent = "Copy Link";
                        copyInviteBtn.addEventListener("click", async () => {
                            const ok = await copyTextSafely(latestInvite.url, linkInput);
                            copyInviteBtn.textContent = ok ? "Copied!" : "Select & Ctrl+C";
                            setTimeout(() => {
                                if (copyInviteBtn.isConnected) {
                                    copyInviteBtn.textContent = "Copy Link";
                                }
                            }, 2000);
                        });

                        linkBox.append(linkInput, copyInviteBtn);
                        shareSection.appendChild(linkBox);
                    }

                    // Active & historical invitations management
                    const invitesWrap = document.createElement("div");
                    invitesWrap.style.marginTop = "12px";

                    const invitesHeading = document.createElement("div");
                    invitesHeading.style.display = "flex";
                    invitesHeading.style.justifyContent = "space-between";
                    invitesHeading.style.alignItems = "center";

                    const invitesTitle = document.createElement("strong");
                    invitesTitle.style.fontSize = "13px";
                    invitesTitle.textContent = "Invitations";

                    const refreshInvitesBtn = document.createElement("button");
                    refreshInvitesBtn.type = "button";
                    refreshInvitesBtn.className = "collab-btn-secondary";
                    refreshInvitesBtn.style.padding = "4px 9px";
                    refreshInvitesBtn.style.fontSize = "12px";
                    refreshInvitesBtn.disabled = isInviteBusy;
                    refreshInvitesBtn.textContent = "Refresh";
                    refreshInvitesBtn.addEventListener("click", async () => {
                        isInviteBusy = true;
                        render("", "");
                        try {
                            invites = await listRoomInvites(currentRoom.id);
                            isInviteBusy = false;
                            render("", "");
                        } catch (err) {
                            isInviteBusy = false;
                            render("", err.message);
                        }
                    });

                    invitesHeading.append(invitesTitle, refreshInvitesBtn);
                    invitesWrap.appendChild(invitesHeading);

                    if (confirmRevokeInvite) {
                        const confirmBox = document.createElement("div");
                        confirmBox.className = "collab-confirm-box";
                        const msg = document.createElement("div");
                        msg.textContent = `Revoke invite ${String(confirmRevokeInvite.id).slice(0, 8)}...? Anyone with this link will immediately lose the ability to join.`;
                        const cRow = document.createElement("div");
                        cRow.className = "collab-btn-row";

                        const confirmBtn = document.createElement("button");
                        confirmBtn.type = "button";
                        confirmBtn.className = "collab-btn-danger";
                        confirmBtn.disabled = isInviteBusy;
                        confirmBtn.textContent = isInviteBusy ? "Revoking..." : "Confirm Revoke";
                        confirmBtn.addEventListener("click", async () => {
                            const target = confirmRevokeInvite;
                            isInviteBusy = true;
                            render("", "");
                            try {
                                await revokeRoomInvite(currentRoom.id, target.id);
                                confirmRevokeInvite = null;
                                invites = await listRoomInvites(currentRoom.id);
                                isInviteBusy = false;
                                render(`Revoked invitation ${String(target.id).slice(0, 8)}...`, "");
                            } catch (err) {
                                isInviteBusy = false;
                                render("", err.message);
                            }
                        });

                        const cancelBtn = document.createElement("button");
                        cancelBtn.type = "button";
                        cancelBtn.className = "collab-btn-secondary";
                        cancelBtn.disabled = isInviteBusy;
                        cancelBtn.textContent = "Cancel";
                        cancelBtn.addEventListener("click", () => {
                            confirmRevokeInvite = null;
                            render("", "");
                        });

                        cRow.append(confirmBtn, cancelBtn);
                        confirmBox.append(msg, cRow);
                        invitesWrap.appendChild(confirmBox);
                    }

                    if (invites.length === 0) {
                        const noInvites = document.createElement("p");
                        noInvites.className = "collab-muted";
                        noInvites.textContent = "No invitations generated yet for this room.";
                        invitesWrap.appendChild(noInvites);
                    } else {
                        for (const inv of invites) {
                            const item = document.createElement("div");
                            item.className = "collab-invite-item";

                            const meta = document.createElement("div");
                            meta.className = "collab-invite-meta";

                            const topLine = document.createElement("div");
                            topLine.style.display = "flex";
                            topLine.style.alignItems = "center";
                            topLine.style.gap = "8px";

                            const idSpan = document.createElement("span");
                            idSpan.style.fontWeight = "600";
                            idSpan.textContent = `#${String(inv.id).slice(0, 8)}`;

                            const badge = document.createElement("span");
                            const statusClass = inv.status === "ACTIVE"
                                ? " status-active"
                                : (inv.status === "REVOKED" ? " status-revoked" : "");
                            badge.className = `collab-role-badge${statusClass}`;
                            badge.textContent = inv.status;

                            const usesSpan = document.createElement("span");
                            usesSpan.className = "collab-muted";
                            const maxLabel = inv.maxUses === null || inv.maxUses === undefined ? "Unlimited" : String(inv.maxUses);
                            usesSpan.textContent = `Uses: ${inv.useCount} / ${maxLabel}`;

                            topLine.append(idSpan, badge, usesSpan);

                            const timeLine = document.createElement("div");
                            timeLine.className = "collab-muted";
                            timeLine.textContent = `Created: ${formatInviteDate(inv.createdAt)} · Expires: ${formatInviteDate(inv.expiresAt)}`;

                            meta.append(topLine, timeLine);
                            item.appendChild(meta);

                            if (inv.status === "ACTIVE") {
                                const revokeBtn = document.createElement("button");
                                revokeBtn.type = "button";
                                revokeBtn.className = "collab-btn-danger";
                                revokeBtn.disabled = isInviteBusy;
                                revokeBtn.textContent = "Revoke";
                                revokeBtn.addEventListener("click", () => {
                                    confirmRevokeInvite = inv;
                                    render("", "");
                                });
                                item.appendChild(revokeBtn);
                            }

                            invitesWrap.appendChild(item);
                        }
                    }

                    shareSection.appendChild(invitesWrap);
                } else if (members.length > 0) {
                    const memList = document.createElement("div");
                    memList.className = "collab-muted";
                    memList.style.marginTop = "8px";
                    memList.textContent = "Members: " + members.map(m => `${m.username} (${m.role})`).join(", ");
                    shareSection.appendChild(memList);
                }

                card.appendChild(shareSection);
            }

            // Account footer
            const footer = document.createElement("div");
            footer.className = "collab-section";
            const signOutBtn = document.createElement("button");
            signOutBtn.type = "button";
            signOutBtn.className = "collab-btn-secondary";
            signOutBtn.textContent = "Sign out";
            signOutBtn.addEventListener("click", async () => {
                await logoutUser().catch(() => {});
                currentUser = null;
                currentRoom = null;
                updateTopbarLabels();
                if (callbacks?.onRoleChanged) {
                    callbacks.onRoleChanged(null, null, null);
                }
                if (callbacks?.onDisconnectRoom) {
                    await callbacks.onDisconnectRoom();
                }
                showAuthModal("You have signed out.");
            });
            footer.appendChild(signOutBtn);
            card.appendChild(footer);
        };

        render();

        activeModalMembershipHandler = (event) => {
            if (!currentRoom || event?.roomId !== currentRoom.id) return;
            members = mergeMemberListFromEvent(members, event);
            if (currentUser && event.userId === currentUser.id && event.role) {
                rooms = rooms.map(r => r.id === event.roomId ? { ...r, role: event.role } : r);
            }
            const activeEl = document.activeElement;
            const isTypingInInput = activeEl && card.contains(activeEl) && activeEl.tagName === "INPUT";
            if (!isTypingInInput) {
                render();
            }
        };
    });
}

async function handlePostAuthNavigation() {
    const params = new URLSearchParams(window.location.search);
    const requestedRoomId = params.get("room")?.trim();
    const inviteToken = params.get("invite")?.trim();

    if (requestedRoomId && inviteToken) {
        try {
            const joinedRoom = await acceptRoomInvite(requestedRoomId, inviteToken);
            await activateRoom(joinedRoom);
            return;
        } catch (err) {
            await showRoomsModal(`Invite rejected: ${err.message}`);
            return;
        }
    }

    if (requestedRoomId) {
        try {
            const room = await getRoomDetails(requestedRoomId);
            await activateRoom(room);
            return;
        } catch (err) {
            await showRoomsModal(`Access denied to room "${requestedRoomId}": ${err.message}`);
            return;
        }
    }

    await showRoomsModal();
}

export async function initCollaborationAccess(options) {
    callbacks = options;
    ensureStyles();

    const topbarLeft = document.querySelector(".topbar-left");
    const topbarRight = document.querySelector(".topbar-right");

    roomBtnEl = document.createElement("button");
    roomBtnEl.type = "button";
    roomBtnEl.id = "btn-collab-rooms";
    roomBtnEl.className = "collab-top-btn collab-top-btn-truncate";
    roomBtnEl.textContent = "Rooms";
    roomBtnEl.addEventListener("click", () => showRoomsModal());

    manageMembersBtnEl = document.createElement("button");
    manageMembersBtnEl.type = "button";
    manageMembersBtnEl.id = "btn-collab-members";
    manageMembersBtnEl.className = "collab-top-btn collab-top-btn-accent";
    manageMembersBtnEl.textContent = "Manage Members";
    manageMembersBtnEl.style.display = "none";
    manageMembersBtnEl.addEventListener("click", () => showManageMembersModal());

    roleBadgeEl = document.createElement("span");
    roleBadgeEl.id = "collab-role-badge";
    roleBadgeEl.className = "collab-role-badge";
    roleBadgeEl.style.display = "none";

    if (topbarLeft) {
        const roomGroup = document.createElement("div");
        roomGroup.id = "collab-room-group";
        roomGroup.className = "topbar-room-group";
        roomGroup.append(roomBtnEl, roleBadgeEl, manageMembersBtnEl);
        topbarLeft.appendChild(roomGroup);
    }

    if (topbarRight) {
        authBtnEl = document.createElement("button");
        authBtnEl.type = "button";
        authBtnEl.id = "btn-collab-auth";
        authBtnEl.className = "collab-top-btn collab-top-btn-truncate";
        authBtnEl.textContent = "Sign in";
        authBtnEl.addEventListener("click", () => {
            if (currentUser) {
                showRoomsModal();
            } else {
                showAuthModal();
            }
        });

        topbarRight.insertBefore(authBtnEl, topbarRight.firstChild);
        if (!topbarLeft) {
            topbarRight.insertBefore(manageMembersBtnEl, authBtnEl);
            topbarRight.insertBefore(roleBadgeEl, manageMembersBtnEl);
            topbarRight.insertBefore(roomBtnEl, roleBadgeEl);
        }
    }

    try {
        currentUser = await setAuthReadyPromise(fetchCurrentUser());
    } catch {
        currentUser = null;
    }

    updateTopbarLabels();
    if (callbacks?.onUserChanged && currentUser) {
        callbacks.onUserChanged(currentUser);
    }

    if (!currentUser) {
        showAuthModal();
        return;
    }

    await handlePostAuthNavigation();
}
