
import { Client } from "@stomp/stompjs";
import { requestWsTicket } from "./auth-api.js";
import { WS_BASE_URL } from "../../core/config.js";

const BASE_RECONNECT_DELAY_MS = 1500;
const MAX_RECONNECT_DELAY_MS = 30000;

let stompClient = null;
let drawingSubscription = null;
let snapshotSubscription = null;
let currentRoomId = null;
let presenceSubscription = null;
let presenceSnapshotSubscription = null;
let cursorSubscription = null;
let cursorLeftSubscription = null;
let deltaSubscription = null;
let selectionSubscription = null;
let lockSubscription = null;
let membershipSubscription = null;
let connectionSeq = 0;
let reconnectAttempts = 0;
let connectTransitionPromise = Promise.resolve();
let collaborationCanEdit = true;

export function setCollaborationCanEdit(canEdit) {
    collaborationCanEdit = Boolean(canEdit);
}

export function computeReconnectDelayMs(attempt, randomFn = Math.random) {
    const exp = Math.min(Math.max(0, attempt), 4);
    const base = Math.min(MAX_RECONNECT_DELAY_MS, BASE_RECONNECT_DELAY_MS * Math.pow(2, exp));
    const jitterMultiplier = 0.8 + (randomFn() * 0.4);
    return Math.round(base * jitterMultiplier);
}

// Returns true if connected to the collaborative drawing backend over WebSocket.
export function isCollaborationConnected() {
    return stompClient !== null && stompClient.connected === true;
}

function clearSubscriptions() {
    drawingSubscription?.unsubscribe();
    drawingSubscription = null;
    snapshotSubscription?.unsubscribe();
    snapshotSubscription = null;
    presenceSubscription?.unsubscribe();
    presenceSubscription = null;
    presenceSnapshotSubscription?.unsubscribe();
    presenceSnapshotSubscription = null;
    cursorSubscription?.unsubscribe();
    cursorSubscription = null;
    cursorLeftSubscription?.unsubscribe();
    cursorLeftSubscription = null;
    deltaSubscription?.unsubscribe();
    deltaSubscription = null;
    selectionSubscription?.unsubscribe();
    selectionSubscription = null;
    lockSubscription?.unsubscribe();
    lockSubscription = null;
    membershipSubscription?.unsubscribe();
    membershipSubscription = null;
}

// Connect to a drawing room.
export function connectDrawingRoom(
    roomId,
    onDrawingReceived,
    username,
    onPresenceReceived,
    onCursorReceived,
    onCursorLeft,
    onDrawingDeltaReceived,
    onSelectionReceived,
    onLockUpdate,
    onSessionEstablished,
    onAuthError,
    extraCallbacks = {}
) {
    const attemptSeq = ++connectionSeq;

    connectTransitionPromise = connectTransitionPromise
        .catch(() => {})
        .then(async () => {
            if (attemptSeq !== connectionSeq) {
                return;
            }

            if (stompClient) {
                const previousClient = stompClient;
                stompClient = null;
                clearSubscriptions();
                previousClient.reconnectDelay = 0;
                await previousClient.deactivate().catch(() => {});
            }

            if (attemptSeq !== connectionSeq) {
                return;
            }

            currentRoomId = roomId;
            reconnectAttempts = 0;

            const client = new Client({
                brokerURL: WS_BASE_URL,
                reconnectDelay: BASE_RECONNECT_DELAY_MS,

                beforeConnect: async () => {
                    if (attemptSeq !== connectionSeq || client !== stompClient) {
                        client.reconnectDelay = 0;
                        const superseded = new Error("WebSocket connection superseded");
                        superseded.superseded = true;
                        throw superseded;
                    }

                    try {
                        const ticketData = await requestWsTicket();
                        if (attemptSeq !== connectionSeq || client !== stompClient) {
                            client.reconnectDelay = 0;
                            const superseded = new Error("WebSocket connection superseded");
                            superseded.superseded = true;
                            throw superseded;
                        }
                        client.brokerURL = `${WS_BASE_URL}?ticket=${encodeURIComponent(ticketData.ticket)}`;
                        if (onSessionEstablished) {
                            onSessionEstablished({
                                clientId: ticketData.clientId,
                                username: ticketData.user?.username || username
                            });
                        }
                    } catch (err) {
                        if (err?.superseded || attemptSeq !== connectionSeq || client !== stompClient) {
                            client.reconnectDelay = 0;
                            throw err;
                        }
                        console.error("[Collab] Failed to acquire WebSocket ticket:", err);
                        if (err?.sessionExpired || err?.status === 401 || err?.status === 403) {
                            client.reconnectDelay = 0;
                            await client.deactivate().catch(() => {});
                            if (client === stompClient) {
                                stompClient = null;
                                currentRoomId = null;
                            }
                            if (onAuthError) {
                                onAuthError(err);
                            }
                        } else {
                            reconnectAttempts += 1;
                            client.reconnectDelay = computeReconnectDelayMs(reconnectAttempts);
                        }
                        throw err;
                    }
                },

                // Runs after successful connection.
                onConnect: () => {
                    if (attemptSeq !== connectionSeq || client !== stompClient) {
                        client.reconnectDelay = 0;
                        client.deactivate().catch(() => {});
                        return;
                    }

                    reconnectAttempts = 0;
                    client.reconnectDelay = BASE_RECONNECT_DELAY_MS;
                    console.log("Connected to drawing room:", roomId);

                    // Listen for future drawing updates.
                    drawingSubscription = client.subscribe(
                        `/topic/rooms/${roomId}/drawing`,
                        (frame) => {
                            const message = JSON.parse(frame.body);
                            onDrawingReceived(message);
                        }
                    );

                    // Listen for live online-user updates.
                    presenceSubscription = client.subscribe(
                        `/topic/rooms/${roomId}/presence`,
                        (frame) => {
                            const usernames = JSON.parse(frame.body);
                            if (onPresenceReceived) {
                                onPresenceReceived(usernames);
                            }
                        }
                    );

                    // Fetch guaranteed initial online-user snapshot on subscribe (avoids join/subscribe race).
                    presenceSnapshotSubscription = client.subscribe(
                        `/app/rooms/${roomId}/presence`,
                        (frame) => {
                            const usernames = JSON.parse(frame.body);
                            if (onPresenceReceived) {
                                onPresenceReceived(usernames);
                            }
                        }
                    );

                    // Listen for cursor movements from other users.
                    cursorSubscription = client.subscribe(
                        `/topic/rooms/${roomId}/cursor`,
                        (frame) => {
                            const cursorMessage = JSON.parse(frame.body);
                            if (onCursorReceived) {
                                onCursorReceived(cursorMessage);
                            }
                        }
                    );

                    // Receive individual drawing changes from the backend.
                    deltaSubscription = client.subscribe(
                        `/topic/rooms/${roomId}/drawing-delta`,
                        (frame) => {
                            const message = JSON.parse(frame.body);
                            if (onDrawingDeltaReceived) {
                                onDrawingDeltaReceived(message);
                            }
                        }
                    );

                    // Receive selection updates from other collaborators.
                    selectionSubscription = client.subscribe(
                        `/topic/rooms/${roomId}/selection`,
                        (frame) => {
                            const message = JSON.parse(frame.body);
                            if (onSelectionReceived) {
                                onSelectionReceived(message);
                            }
                        }
                    );

                    // Receive collaborative lock updates.
                    lockSubscription = client.subscribe(
                        `/topic/rooms/${roomId}/locks`,
                        (frame) => {
                            const message = JSON.parse(frame.body);
                            if (onLockUpdate) {
                                onLockUpdate(message);
                            }
                        }
                    );

                    // Listen when another user's cursor leaves the room.
                    cursorLeftSubscription = client.subscribe(
                        `/topic/rooms/${roomId}/cursor-left`,
                        (frame) => {
                            const disconnectedSessionId = frame.body;
                            if (onCursorLeft) {
                                onCursorLeft(disconnectedSessionId);
                            }
                        }
                    );

                    // Listen for real-time room membership and role updates.
                    membershipSubscription = client.subscribe(
                        `/topic/rooms/${roomId}/members`,
                        (frame) => {
                            const message = JSON.parse(frame.body);
                            if (extraCallbacks?.onMembershipChanged) {
                                extraCallbacks.onMembershipChanged(message);
                            }
                        }
                    );

                    // Tell the backend that this user has joined.
                    client.publish({
                        destination: `/app/rooms/${roomId}/join`,
                        body: ""
                    });

                    // Request the previous room drawing.
                    snapshotSubscription = client.subscribe(
                        `/app/rooms/${roomId}/drawing`,
                        (frame) => {
                            const message = JSON.parse(frame.body);

                            if (!Array.isArray(message.elements)) {
                                return;
                            }

                            // Ignore an empty initial drawing.
                            if (
                                message.sender === "server" &&
                                message.elements.length === 0
                            ) {
                                return;
                            }

                            onDrawingReceived(message);
                        }
                    );
                },

                onStompError: async (frame) => {
                    if (attemptSeq !== connectionSeq || client !== stompClient) {
                        return;
                    }
                    const errorCode = frame.headers?.["x-error-code"] || "";
                    const msg = frame.headers?.message || frame.body || "STOMP connection rejected";
                    const isReadOnlyError =
                        errorCode === "READ_ONLY" ||
                        /read-only room members/i.test(msg);

                    console.error("STOMP error:", msg, errorCode ? `(${errorCode})` : "");
                    client.reconnectDelay = 0;
                    await client.deactivate().catch(() => {});
                    if (client === stompClient) {
                        stompClient = null;
                        currentRoomId = null;
                    }

                    if (isReadOnlyError && extraCallbacks?.onStompPermissionError) {
                        extraCallbacks.onStompPermissionError({
                            code: errorCode || "READ_ONLY",
                            message: msg,
                            roomId
                        });
                        return;
                    }

                    if (onAuthError) {
                        const err = new Error(msg);
                        err.status = 403;
                        err.sessionExpired = false;
                        onAuthError(err);
                    }
                },

                onWebSocketClose: async (event) => {
                    if (attemptSeq !== connectionSeq || client !== stompClient) {
                        return;
                    }
                    if (event && (event.code === 4003 || event.code === 4401 || event.code === 4403)) {
                        client.reconnectDelay = 0;
                        await client.deactivate().catch(() => {});
                        if (client === stompClient) {
                            stompClient = null;
                            currentRoomId = null;
                        }
                        if (onAuthError) {
                            const defaultMsg = event.code === 4401
                                ? "Your session has expired or was signed out. Please sign in again."
                                : "You no longer have access to this room.";
                            const err = new Error(event.reason || defaultMsg);
                            err.status = event.code === 4401 ? 401 : 403;
                            err.sessionExpired = event.code === 4401 || event.code === 4403;
                            err.evicted = event.code === 4003;
                            onAuthError(err);
                        }
                    } else if (event && event.code !== 1000) {
                        reconnectAttempts += 1;
                        client.reconnectDelay = computeReconnectDelayMs(reconnectAttempts);
                    }
                },

                onWebSocketError: (event) => {
                    if (attemptSeq !== connectionSeq || client !== stompClient) {
                        return;
                    }
                    reconnectAttempts += 1;
                    client.reconnectDelay = computeReconnectDelayMs(reconnectAttempts);
                    console.error("WebSocket error:", event);
                }
            });

            stompClient = client;
            client.activate();
        });

    return connectTransitionPromise;
}

    


// Send individual drawing changes to the backend.
export function sendDrawingDelta(
    sender,
    upsertedElements = [],
    deletedElementVersions = {}
) {

    if (!currentRoomId || !collaborationCanEdit) {
        return;
    }

    if (!stompClient || !stompClient.connected) {
        console.warn("WebSocket is not connected");
        return;
    }

    stompClient.publish({

        destination: `/app/rooms/${currentRoomId}/drawing-delta`,

        body: JSON.stringify({
            sender: sender,
            upsertedElements: upsertedElements,
            deletedElementVersions: deletedElementVersions
        })

    });
}


export async function disconnectDrawingRoom() {
    connectionSeq += 1;
    reconnectAttempts = 0;

    clearSubscriptions();

    // Disconnect the WebSocket connection.
    if (stompClient) {
        const clientToClose = stompClient;
        stompClient = null;
        clientToClose.reconnectDelay = 0;
        await clientToClose.deactivate().catch(() => {});
    }

    currentRoomId = null;
}

// Send selection updates to other collaborators.
export function sendSelectionUpdate(
    sender,
    clientId,
    selectedElementIds,
    editingElementIds = undefined
) {
    if (!stompClient || !stompClient.connected) {
        return;
    }

    const message = {
        sender: sender,
        clientId: clientId,
        selectedElementIds: selectedElementIds
    };

    // Include editing information only when explicitly provided.
    if (editingElementIds !== undefined) {
        message.editingElementIds = editingElementIds;
    }

    stompClient.publish({
        destination: `/app/rooms/${currentRoomId}/selection`,
        body: JSON.stringify(message)
    });
}


// Send the current user's cursor position.
export function sendCursorUpdate(sender, cursorId, x, y) {

    if (!stompClient || !stompClient.connected) {
        return;
    }

    stompClient.publish({

        destination: `/app/rooms/${currentRoomId}/cursor`,

        body: JSON.stringify({
            sender: sender,
            cursorId: cursorId,
            x: x,
            y: y
        })

    });
}

// Request ownership of an element lock.
export function requestElementLock(elementId, username,clientId) {

    if (!collaborationCanEdit) {
        return false;
    }

    if (!stompClient || !stompClient.connected) {
        console.warn("[Lock] Cannot request lock: WebSocket disconnected");
        return false;
    }

    stompClient.publish({
        destination: `/app/rooms/${currentRoomId}/lock`,

        body: JSON.stringify({
            elementId: elementId,
            username: username,
            clientId: clientId
        })
    });

    return true;
}


// Release an element lock owned by this session.
export function releaseElementLock(elementId) {

    if (!collaborationCanEdit) {
        return false;
    }

    if (!stompClient || !stompClient.connected) {
        console.warn("[Lock] Cannot release lock: WebSocket disconnected");
        return false;
    }

    stompClient.publish({
        destination: `/app/rooms/${currentRoomId}/unlock`,

        body: JSON.stringify({
            elementId: elementId
        })
    });

    return true;
}