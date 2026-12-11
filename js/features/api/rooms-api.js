import { getAuthHeaders, clearAuthSession } from "./auth-api.js";

const API_BASE_URL = "http://localhost:8080/api";

async function authedFetch(url, options = {}) {
    const response = await fetch(url, {
        ...options,
        headers: {
            "Content-Type": "application/json",
            ...getAuthHeaders(),
            ...(options.headers || {})
        }
    });

    if (response.status === 401) {
        clearAuthSession();
    }

    const data = await response.json().catch(() => null);
    if (!response.ok) {
        const err = new Error(data?.error || `Request failed (HTTP ${response.status})`);
        err.status = response.status;
        throw err;
    }

    return data;
}

export async function listMyRooms() {
    return authedFetch(`${API_BASE_URL}/rooms`);
}

export async function createPrivateRoom(name) {
    return authedFetch(`${API_BASE_URL}/rooms`, {
        method: "POST",
        body: JSON.stringify({ name })
    });
}

export async function getRoomDetails(roomId) {
    return authedFetch(`${API_BASE_URL}/rooms/${encodeURIComponent(roomId)}`);
}

export async function listRoomMembers(roomId) {
    return authedFetch(`${API_BASE_URL}/rooms/${encodeURIComponent(roomId)}/members`);
}

export async function addRoomMemberByUsername(roomId, username, role = "EDITOR") {
    return authedFetch(`${API_BASE_URL}/rooms/${encodeURIComponent(roomId)}/members`, {
        method: "POST",
        body: JSON.stringify({ username, role })
    });
}

export async function updateRoomMemberRole(roomId, userId, role) {
    return authedFetch(`${API_BASE_URL}/rooms/${encodeURIComponent(roomId)}/members/${encodeURIComponent(userId)}`, {
        method: "PUT",
        body: JSON.stringify({ role })
    });
}

export async function removeRoomMember(roomId, userId) {
    return authedFetch(`${API_BASE_URL}/rooms/${encodeURIComponent(roomId)}/members/${encodeURIComponent(userId)}`, {
        method: "DELETE"
    });
}

export async function createRoomInvite(roomId, expiresInHours = 24, maxUses = 1) {
    return authedFetch(`${API_BASE_URL}/rooms/${encodeURIComponent(roomId)}/invites`, {
        method: "POST",
        body: JSON.stringify({ expiresInHours, maxUses })
    });
}

export async function listRoomInvites(roomId) {
    return authedFetch(`${API_BASE_URL}/rooms/${encodeURIComponent(roomId)}/invites`);
}

export async function revokeRoomInvite(roomId, inviteId) {
    return authedFetch(`${API_BASE_URL}/rooms/${encodeURIComponent(roomId)}/invites/${encodeURIComponent(inviteId)}`, {
        method: "DELETE"
    });
}

export async function acceptRoomInvite(roomId, inviteToken) {
    return authedFetch(`${API_BASE_URL}/rooms/invites/accept`, {
        method: "POST",
        body: JSON.stringify({ roomId, inviteToken })
    });
}

