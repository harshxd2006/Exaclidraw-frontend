import { API_BASE_URL } from "../../core/config.js";

const LEGACY_AUTH_TOKEN_KEY = "exacollab-auth-token";
const AUTH_USER_KEY = "exacollab-auth-user";
const CSRF_COOKIE_NAME = "XSRF-TOKEN";
const CSRF_HEADER_NAME = "X-XSRF-TOKEN";

let inMemoryCsrfToken = "";
let csrfFetchPromise = null;

// Purge any legacy client-stored JWT from pre-R4 sessions.
try {
    if (typeof localStorage !== "undefined") {
        localStorage.removeItem(LEGACY_AUTH_TOKEN_KEY);
    }
} catch {
    // Ignore storage access errors.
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

export function saveAuthSession(user) {
    if (user) {
        localStorage.setItem(AUTH_USER_KEY, JSON.stringify(user));
    }
}

export function clearAuthSession() {
    localStorage.removeItem(LEGACY_AUTH_TOKEN_KEY);
    localStorage.removeItem(AUTH_USER_KEY);
}

function readCookie(name) {
    if (typeof document === "undefined" || !document.cookie) {
        return "";
    }
    const parts = document.cookie.split("; ");
    for (const part of parts) {
        const eqIdx = part.indexOf("=");
        if (eqIdx === -1) continue;
        const cookieName = part.slice(0, eqIdx);
        if (cookieName === name) {
            try {
                return decodeURIComponent(part.slice(eqIdx + 1));
            } catch {
                return part.slice(eqIdx + 1);
            }
        }
    }
    return "";
}

function captureCsrfFromResponse(response, payload = null) {
    const headerToken = response?.headers?.get(CSRF_HEADER_NAME);
    if (headerToken) {
        inMemoryCsrfToken = headerToken.trim();
    } else if (payload && typeof payload.csrfToken === "string" && payload.csrfToken) {
        inMemoryCsrfToken = payload.csrfToken.trim();
    }
}

export function getCurrentCsrfToken() {
    return readCookie(CSRF_COOKIE_NAME) || inMemoryCsrfToken || "";
}

export async function ensureCsrfToken(forceRefresh = false) {
    if (!forceRefresh) {
        const existing = getCurrentCsrfToken();
        if (existing) {
            return existing;
        }
    } else {
        inMemoryCsrfToken = "";
    }

    if (!csrfFetchPromise) {
        csrfFetchPromise = (async () => {
            try {
                const response = await fetch(`${API_BASE_URL}/auth/csrf`, {
                    method: "GET",
                    credentials: "include"
                });
                const data = await response.json().catch(() => null);
                captureCsrfFromResponse(response, data);
                return getCurrentCsrfToken();
            } finally {
                csrfFetchPromise = null;
            }
        })();
    }

    return csrfFetchPromise;
}

export async function apiFetch(url, options = {}) {
    const method = (options.method || "GET").toUpperCase();
    const isMutating = method !== "GET" && method !== "HEAD" && method !== "OPTIONS";
    const { _csrfRetried = false, ...fetchOptions } = options;

    const headers = { ...(fetchOptions.headers || {}) };
    if (isMutating && !headers[CSRF_HEADER_NAME]) {
        const csrfToken = await ensureCsrfToken();
        if (csrfToken) {
            headers[CSRF_HEADER_NAME] = csrfToken;
        }
    }

    const response = await fetch(url, {
        ...fetchOptions,
        credentials: "include",
        headers
    });

    captureCsrfFromResponse(response);

    // If CSRF cookie rotated or mismatched on a mutating call, refresh CSRF once and retry.
    if (isMutating && !_csrfRetried && response.status === 403) {
        const errBody = await response.clone().json().catch(() => null);
        if (!errBody?.error || errBody.error === "Access denied") {
            const refreshedToken = await ensureCsrfToken(true);
            if (refreshedToken) {
                return apiFetch(url, {
                    ...fetchOptions,
                    headers: {
                        ...(fetchOptions.headers || {}),
                        [CSRF_HEADER_NAME]: refreshedToken
                    },
                    _csrfRetried: true
                });
            }
        }
    }

    return response;
}

async function parseError(response, fallback) {
    const data = await response.json().catch(() => null);
    return data?.error || `${fallback} (HTTP ${response.status})`;
}

export async function registerUser(username, password) {
    const response = await apiFetch(`${API_BASE_URL}/auth/register`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ username, password })
    });

    if (!response.ok) {
        throw new Error(await parseError(response, "Registration failed"));
    }

    const data = await response.json();
    saveAuthSession(data.user);
    return data;
}

export async function loginUser(username, password) {
    const response = await apiFetch(`${API_BASE_URL}/auth/login`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ username, password })
    });

    if (!response.ok) {
        throw new Error(await parseError(response, "Login failed"));
    }

    const data = await response.json();
    saveAuthSession(data.user);
    return data;
}

export async function logoutUser() {
    try {
        await apiFetch(`${API_BASE_URL}/auth/logout`, { method: "POST" });
    } finally {
        clearAuthSession();
        inMemoryCsrfToken = "";
    }
}

export async function fetchCurrentUser() {
    const response = await apiFetch(`${API_BASE_URL}/auth/me`, {
        method: "GET"
    });

    if (response.status === 401 || response.status === 403) {
        clearAuthSession();
        return null;
    }

    if (!response.ok) {
        throw new Error(await parseError(response, "Failed to verify session"));
    }

    const user = await response.json();
    saveAuthSession(user);
    return user;
}

export async function requestWsTicket() {
    const response = await apiFetch(`${API_BASE_URL}/auth/ws-ticket`, {
        method: "POST"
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
