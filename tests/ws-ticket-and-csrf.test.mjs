import assert from "node:assert/strict";
import { registerHooks } from "node:module";
import test from "node:test";

const createdClients = [];
const mockStompSource = `
export class Client {
    constructor(config) {
        Object.assign(this, config);
        this.connected = false;
        this.deactivated = false;
        this.subscriptions = [];
        this.published = [];
        globalThis.__MOCK_STOMP_CLIENTS__.push(this);
    }
    activate() {
        this.activated = true;
    }
    async deactivate() {
        this.deactivated = true;
        this.connected = false;
    }
    subscribe(dest, cb) {
        const sub = { dest, cb, unsubscribed: false, unsubscribe() { this.unsubscribed = true; } };
        this.subscriptions.push(sub);
        return sub;
    }
    publish(msg) {
        this.published.push(msg);
    }
}
`;

registerHooks({
    resolve(specifier, context, nextResolve) {
        if (specifier === "@stomp/stompjs") {
            return { shortCircuit: true, url: "data:text/javascript," + encodeURIComponent(mockStompSource) };
        }
        return nextResolve(specifier, context);
    }
});

// Minimal browser globals for testing ES modules in Node.
const store = new Map();
globalThis.__MOCK_STOMP_CLIENTS__ = createdClients;
globalThis.localStorage = {
    getItem(k) { return store.has(k) ? store.get(k) : null; },
    setItem(k, v) { store.set(k, String(v)); },
    removeItem(k) { store.delete(k); }
};
globalThis.window = {
    location: { protocol: "https:", hostname: "app.example.com", origin: "https://app.example.com", host: "app.example.com" }
};
globalThis.__EXACOLLAB_CONFIG__ = {
    apiBaseUrl: "https://exacollab-backend.onrender.com/api",
    wsBaseUrl: "wss://exacollab-backend.onrender.com/ws"
};

const authApi = await import("../js/features/api/auth-api.js");
const drawingSync = await import("../js/features/api/drawing-sync.js");

function jsonResponse(status, body, headers = {}) {
    const hdrMap = new Map(Object.entries(headers).map(([k, v]) => [k.toLowerCase(), v]));
    return {
        status,
        ok: status >= 200 && status < 300,
        headers: {
            get(name) {
                return hdrMap.get(String(name).toLowerCase()) ?? null;
            }
        },
        clone() {
            return jsonResponse(status, body, headers);
        },
        async json() {
            return body;
        }
    };
}

test("requestWsTicket recovers automatically from rotated CSRF 403 and preserves valid session", async () => {
    store.clear();
    authApi.saveAuthSession({ id: "u1", username: "alice" });
    let csrfRefreshCalls = 0;
    let ticketAttempts = 0;

    globalThis.fetch = async (url, opts = {}) => {
        if (String(url).includes("/auth/csrf")) {
            csrfRefreshCalls += 1;
            const tok = csrfRefreshCalls === 1 ? "csrf-initial" : "csrf-rotated";
            return jsonResponse(200, { csrfToken: tok }, { "x-xsrf-token": tok });
        }
        if (String(url).endsWith("/auth/ws-ticket")) {
            ticketAttempts += 1;
            assert.equal(opts.credentials, "include");
            if (ticketAttempts === 1) {
                return jsonResponse(403, { error: "Access denied" });
            }
            assert.equal(opts.headers["X-XSRF-TOKEN"], "csrf-rotated");
            return jsonResponse(200, { ticket: "ticket-ok-1", clientId: "client-1", user: { username: "alice" } });
        }
        throw new Error(`Unexpected URL: ${url}`);
    };

    const ticket = await authApi.requestWsTicket();
    assert.equal(ticket.ticket, "ticket-ok-1");
    assert.equal(csrfRefreshCalls, 2);
    assert.equal(ticketAttempts, 2);
    assert.deepEqual(authApi.getStoredUser(), { id: "u1", username: "alice" });
});

test("requestWsTicket distinguishes persistent 403 Access denied from 401 Session expired", async () => {
    store.clear();
    authApi.saveAuthSession({ id: "u1", username: "alice" });

    globalThis.fetch = async (url) => {
        if (String(url).includes("/auth/csrf")) {
            return jsonResponse(200, { csrfToken: "csrf-fixed" }, { "x-xsrf-token": "csrf-fixed" });
        }
        return jsonResponse(403, { error: "Access denied" });
    };

    await assert.rejects(
        () => authApi.requestWsTicket(),
        (err) => err.status === 403 && err.sessionExpired === false && err.csrfRejected === true && !err.message.includes("Session expired")
    );
    assert.deepEqual(authApi.getStoredUser(), { id: "u1", username: "alice" });

    globalThis.fetch = async (url) => {
        if (String(url).includes("/auth/csrf")) {
            return jsonResponse(200, { csrfToken: "csrf-fixed" }, { "x-xsrf-token": "csrf-fixed" });
        }
        return jsonResponse(401, { error: "Authentication required" });
    };

    await assert.rejects(
        () => authApi.requestWsTicket(),
        (err) => err.status === 401 && err.sessionExpired === true && err.message.includes("Session expired")
    );
    assert.equal(authApi.getStoredUser(), null);
});

test("requestWsTicket waits for auth restoration before sending ticket requests", async () => {
    store.clear();
    const events = [];
    let releaseAuth;
    const gate = new Promise((resolve) => { releaseAuth = resolve; });
    authApi.setAuthReadyPromise(gate);

    globalThis.fetch = async (url) => {
        if (String(url).includes("/auth/csrf")) {
            events.push("csrf");
            return jsonResponse(200, { csrfToken: "csrf-sync" }, { "x-xsrf-token": "csrf-sync" });
        }
        events.push("ws-ticket");
        return jsonResponse(403, { error: "Access denied" });
    };

    const ticketPromise = authApi.requestWsTicket().catch((e) => e);
    events.push("before-auth-ready");
    releaseAuth();
    await ticketPromise;

    assert.ok(events.indexOf("before-auth-ready") < events.indexOf("ws-ticket"));
    authApi.setAuthReadyPromise(Promise.resolve());
});

test("connectDrawingRoom cancels superseded room attempts and handles transient vs 401 failures", async () => {
    createdClients.length = 0;
    store.clear();
    authApi.saveAuthSession({ id: "u1", username: "alice" });

    let ticketIndex = 0;
    globalThis.fetch = async (url) => {
        if (String(url).includes("/auth/csrf")) {
            return jsonResponse(200, { csrfToken: "csrf-ws" }, { "x-xsrf-token": "csrf-ws" });
        }
        ticketIndex += 1;
        return jsonResponse(200, {
            ticket: `t-${ticketIndex}`,
            clientId: `cid-${ticketIndex}`,
            user: { username: "alice" }
        });
    };

    const authErrors = [];
    const first = drawingSync.connectDrawingRoom("room-a", () => {}, "alice");
    const second = drawingSync.connectDrawingRoom(
        "room-b",
        () => {},
        "alice",
        null, null, null, null, null, null, null,
        (err) => authErrors.push(err)
    );
    await Promise.all([first, second]);

    // Only room-b's client should have been activated (room-a superseded before activation).
    assert.equal(createdClients.length, 1);
    const activeClient = createdClients[0];
    assert.equal(activeClient.activated, true);

    // Transient 503 increases exponential backoff without calling onAuthError.
    globalThis.fetch = async () => jsonResponse(503, { error: "Service unavailable" });
    await assert.rejects(() => activeClient.beforeConnect(), (e) => e.status === 503 && e.transient === true);
    assert.ok(activeClient.reconnectDelay >= 2400 && activeClient.reconnectDelay <= 3600);
    assert.equal(authErrors.length, 0);

    // Real 401 stops reconnect loop cleanly and notifies caller.
    globalThis.fetch = async () => jsonResponse(401, { error: "Authentication required" });
    await assert.rejects(() => activeClient.beforeConnect(), (e) => e.status === 401 && e.sessionExpired === true);
    assert.equal(activeClient.reconnectDelay, 0);
    assert.equal(activeClient.deactivated, true);
    assert.equal(authErrors.length, 1);

    await drawingSync.disconnectDrawingRoom();
});

test("computeReconnectDelayMs applies bounded exponential backoff with jitter", () => {
    assert.equal(drawingSync.computeReconnectDelayMs(0, () => 0.5), 1500);
    assert.equal(drawingSync.computeReconnectDelayMs(1, () => 0.5), 3000);
    assert.equal(drawingSync.computeReconnectDelayMs(2, () => 0.5), 6000);
    assert.equal(drawingSync.computeReconnectDelayMs(10, () => 0.5), 24000);
    assert.equal(drawingSync.computeReconnectDelayMs(10, () => 0.0), 19200);
    assert.equal(drawingSync.computeReconnectDelayMs(10, () => 1.0), 28800);
});
