import { createServer } from "node:http";
import { readFile } from "node:fs/promises";

const backend = new URL(process.env.DANPLUS_SUPABASE_URL ?? "");
const key = process.env.DANPLUS_SUPABASE_PUBLIC_KEY?.trim() ?? "";
const legacyAnon = (() => {
    try {
        const parts = key.split(".");
        return parts.length === 3 && JSON.parse(Buffer.from(parts[1], "base64url")).role === "anon";
    } catch {
        return false;
    }
})();
if (backend.protocol !== "https:" || backend.username || backend.password ||
    backend.pathname !== "/" || backend.search || backend.hash ||
    (!/^sb_publishable_[a-zA-Z0-9_-]+$/.test(key) && !legacyAnon)) {
    throw new Error("Configure an HTTPS Supabase origin and a public key");
}

const files = new Map([
    ["/link", ["text/html; charset=utf-8", await readFile(new URL("./index.html", import.meta.url))]],
    ["/portal.mjs", ["text/javascript; charset=utf-8", await readFile(new URL("./portal.mjs", import.meta.url))]],
    ["/runtime-config", ["application/json; charset=utf-8", JSON.stringify({ url: backend.origin, key })]],
]);
files.set("/tv-login", files.get("/link"));
// VN03B: explicitly gated, static-only client, never a credential or session relay.
if (process.env.DANPLUS_ASK_PAIRING_ENABLE === "true") {
    files.set("/ask-pairing", ["text/html; charset=utf-8", await readFile(new URL("./ask-pairing.html", import.meta.url))]);
    files.set("/ask-pairing.mjs", ["text/javascript; charset=utf-8", await readFile(new URL("./ask-pairing.mjs", import.meta.url))]);
}

const reportsUrl = process.env.DANPLUS_REPORTS_SUPABASE_URL?.trim();
const reportsKey = process.env.DANPLUS_REPORTS_SUPABASE_PUBLIC_KEY?.trim();
let reports;
if (reportsUrl || reportsKey) {
    const origin = new URL(reportsUrl ?? "");
    const anon = (() => {
        try {
            const parts = reportsKey?.split(".") ?? [];
            return parts.length === 3 && JSON.parse(Buffer.from(parts[1], "base64url")).role === "anon";
        } catch { return false; }
    })();
    if (origin.protocol !== "https:" || origin.username || origin.password ||
        origin.pathname !== "/" || origin.search || origin.hash ||
        (!/^sb_publishable_[a-zA-Z0-9_-]+$/.test(reportsKey ?? "") && !anon)) {
        throw new Error("Configure the reports HTTPS Supabase origin and public key");
    }
    reports = origin;
    files.set("/relatorios", ["text/html; charset=utf-8", await readFile(new URL("./support.html", import.meta.url))]);
    files.set("/support.mjs", ["text/javascript; charset=utf-8", await readFile(new URL("./support.mjs", import.meta.url))]);
    files.set("/support-auth.mjs", ["text/javascript; charset=utf-8", await readFile(new URL("./support-auth.mjs", import.meta.url))]);
    files.set("/support.css", ["text/css; charset=utf-8", await readFile(new URL("./support.css", import.meta.url))]);
    files.set("/support-config", ["application/json; charset=utf-8", JSON.stringify({ url: reports.origin, key: reportsKey })]);
}

const server = createServer((request, response) => {
    const path = request.url?.split("?", 1)[0];
    const entry = request.method === "GET" ? files.get(path) : undefined;
    const supportRoute = path === "/relatorios" || path?.startsWith("/support");
    const connectOrigin = supportRoute && reports ? reports.origin : backend.origin;
    const pairingRoute = path === "/ask-pairing" || path === "/ask-pairing.mjs";
    const csp = pairingRoute
        ? "default-src 'none'; script-src 'self'; style-src 'none'; connect-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'; object-src 'none'; worker-src 'none'"
        : `default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self' ${connectOrigin}; base-uri 'none'; frame-ancestors 'none'; form-action 'none'`;
    response.writeHead(entry ? 200 : 404, {
        "Content-Type": entry?.[0] ?? "text/plain; charset=utf-8",
        "Cache-Control": "no-store",
        "Referrer-Policy": "no-referrer",
        "X-Content-Type-Options": "nosniff",
        "Content-Security-Policy": csp,
    });
    response.end(entry?.[1] ?? "Página indisponível.");
});

server.listen(Number(process.env.DANPLUS_PORTAL_PORT ?? 8080), "127.0.0.1");
