// ============================================================================
// Frontend Runtime Endpoint Configuration
// Resolves REST API and WebSocket URLs for local dev and production HTTPS/WSS.
// ============================================================================

function normalizeBaseUrl(url) {
    return typeof url === "string" ? url.trim().replace(/\/+$/, "") : "";
}

function deriveWsUrlFromApi(apiBaseUrl) {
    const parsed = new URL(apiBaseUrl);
    const wsProtocol = parsed.protocol === "https:" ? "wss:" : "ws:";
    const basePath = parsed.pathname.replace(/\/api\/?$/, "").replace(/\/+$/, "");
    return `${wsProtocol}//${parsed.host}${basePath}/ws`;
}

function isLocalHostname(hostname) {
    return hostname === "localhost" || hostname === "127.0.0.1" || hostname === "[::1]" || hostname === "::1";
}

function readMetaContent(doc, name) {
    if (!doc || typeof doc.querySelector !== "function") {
        return "";
    }
    const el = doc.querySelector(`meta[name="${name}"]`);
    return el ? normalizeBaseUrl(el.getAttribute("content") || "") : "";
}

export function resolveEndpoints(runtime = {}) {
    const loc = runtime.location ?? (typeof window !== "undefined" ? window.location : null);
    const cfg = runtime.config ?? (typeof globalThis !== "undefined" ? globalThis.__EXACOLLAB_CONFIG__ : null);
    const doc = runtime.document ?? (typeof document !== "undefined" ? document : null);

    const protocol = loc?.protocol || "http:";
    const hostname = loc?.hostname || "localhost";
    const origin = loc?.origin || "http://localhost:3000";
    const host = loc?.host || "localhost:3000";

    const configuredApi = normalizeBaseUrl(cfg?.apiBaseUrl) || readMetaContent(doc, "exacollab-api-base");
    const configuredWs = normalizeBaseUrl(cfg?.wsBaseUrl) || readMetaContent(doc, "exacollab-ws-base");

    let apiBaseUrl;
    if (configuredApi) {
        apiBaseUrl = configuredApi;
    } else if (protocol === "http:" && isLocalHostname(hostname)) {
        apiBaseUrl = `http://${hostname === "::1" ? "[::1]" : hostname}:8080/api`;
    } else {
        apiBaseUrl = `${normalizeBaseUrl(origin)}/api`;
    }

    let wsBaseUrl;
    if (configuredWs) {
        wsBaseUrl = configuredWs;
    } else if (configuredApi) {
        wsBaseUrl = deriveWsUrlFromApi(apiBaseUrl);
    } else if (protocol === "http:" && isLocalHostname(hostname)) {
        wsBaseUrl = `ws://${hostname === "::1" ? "[::1]" : hostname}:8080/ws`;
    } else {
        const wsProto = protocol === "https:" ? "wss:" : "ws:";
        wsBaseUrl = `${wsProto}//${host}/ws`;
    }

    // Prevent mixed-content downgrades when served over HTTPS.
    if (protocol === "https:") {
        if (!apiBaseUrl.startsWith("https://")) {
            throw new Error(`Insecure API URL blocked under HTTPS: ${apiBaseUrl}`);
        }
        if (!wsBaseUrl.startsWith("wss://")) {
            throw new Error(`Insecure WebSocket URL blocked under HTTPS: ${wsBaseUrl}`);
        }
    }

    return { apiBaseUrl, wsBaseUrl };
}

const resolved = resolveEndpoints();

export const API_BASE_URL = resolved.apiBaseUrl;
export const WS_BASE_URL = resolved.wsBaseUrl;

