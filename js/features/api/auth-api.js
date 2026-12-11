const API_BASE_URL = "http://localhost:8080/api";
const AUTH_TOKEN_KEY = "exacollab-auth-token";
const AUTH_USER_KEY = "exacollab-auth-user";

export function getAuthToken() {
    return localStorage.getItem(AUTH_TOKEN_KEY);
}

export function getStoredUser() {
    const raw = localStorage.getItem(AUTH_USER_KEY);
    if (!raw) return null;
    try {
        return JSON.parse(raw);
    } catch {
        return null;
    }
}

export function saveAuthSession(token, user) {
    if (token) {
        localStorage.setItem(AUTH_TOKEN_KEY, token);
    }
    if (user) {
        localStorage.setItem(AUTH_USER_KEY, JSON.stringify(user));
    }
}

export function clearAuthSession() {
    localStorage.removeItem(AUTH_TOKEN_KEY);
    localStorage.removeItem(AUTH_USER_KEY);
}

export function getAuthHeaders() {
    const token = getAuthToken();
    return token ? { Authorization: `Bearer ${token}` } : {};
}

async function parseError(response, fallback) {
    const data = await response.json().catch(() => null);
    return data?.error || `${fallback} (HTTP ${response.status})`;
}

export async function registerUser(username, password) {
    const response = await fetch(`${API_BASE_URL}/auth/register`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ username, password })
    });

    if (!response.ok) {
        throw new Error(await parseError(response, "Registration failed"));
    }

    const data = await response.json();
    saveAuthSession(data.token, data.user);
    return data;
}

export async function loginUser(username, password) {
    const response = await fetch(`${API_BASE_URL}/auth/login`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ username, password })
    });

    if (!response.ok) {
        throw new Error(await parseError(response, "Login failed"));
    }

    const data = await response.json();
    saveAuthSession(data.token, data.user);
    return data;
}

export async function fetchCurrentUser() {
    const token = getAuthToken();
    if (!token) {
        return null;
    }

    const response = await fetch(`${API_BASE_URL}/auth/me`, {
        headers: getAuthHeaders()
    });

    if (response.status === 401 || response.status === 403) {
        clearAuthSession();
        return null;
    }

    if (!response.ok) {
        throw new Error(await parseError(response, "Failed to verify session"));
    }

    const user = await response.json();
    saveAuthSession(token, user);
    return user;
}

export async function requestWsTicket() {
    const token = getAuthToken();
    if (!token) {
        const err = new Error("Authentication required");
        err.status = 401;
        throw err;
    }

    const response = await fetch(`${API_BASE_URL}/auth/ws-ticket`, {
        method: "POST",
        headers: getAuthHeaders()
    });

    if (response.status === 401 || response.status === 403) {
        clearAuthSession();
        const err = new Error("Session expired. Please sign in again.");
        err.status = response.status;
        throw err;
    }

    if (!response.ok) {
        throw new Error(await parseError(response, "Failed to obtain WebSocket ticket"));
    }

    return response.json();
}

