const NUVIO = "https://api.nuvio.tv";
const LAB = "https://thqbxidirbqvbtbfaudc.supabase.co";
const UUID = /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;
const SHA256 = /^[0-9a-f]{64}$/;
export const MAX_ENVELOPE = 16 * 1024 * 1024;
const MAX_REPLY = MAX_ENVELOPE * 2 + 4096;
const encoder = new TextEncoder();
const FIELDS = ["format", "version", "kdf", "iterations", "salt", "iv", "data"];

type Json = Record<string, unknown>;
type Dependencies = { fetch: typeof fetch; nuvioKey: string; labUrl: string; labKey: string };
class Refusal extends Error {
    readonly status: number;
    readonly code: string;
    constructor(status: number, code: string) {
        super(code);
        this.status = status;
        this.code = code;
    }
}

async function readText(message: Request | Response, max: number): Promise<string> {
    const reader = message.body?.getReader();
    if (!reader) return "";
    const decoder = new TextDecoder("utf-8", { fatal: true, ignoreBOM: true });
    let bytes = 0;
    let text = "";
    for (;;) {
        const next = await reader.read();
        if (next.done) return text + decoder.decode();
        bytes += next.value.byteLength;
        if (bytes > max) {
            await reader.cancel();
            throw new Refusal(413, "too_large");
        }
        text += decoder.decode(next.value, { stream: true });
    }
}

function isObject(value: unknown): value is Json {
    return !!value && typeof value === "object" && !Array.isArray(value);
}

function base64Length(value: unknown): number {
    if (typeof value !== "string" || value.length % 4 !== 0 || !/^[A-Za-z0-9+/]*={0,2}$/.test(value)) return -1;
    // Check the unused bits of the final sextet without decoding a second copy of the payload.
    if (value.endsWith("==")) return /[AQgw]==$/.test(value) ? value.length / 4 * 3 - 2 : -1;
    if (value.endsWith("=")) return /[AEIMQUYcgkosw048]=$/.test(value) ? value.length / 4 * 3 - 1 : -1;
    return value.length / 4 * 3;
}

function validEnvelope(text: string): boolean {
    if (!text || encoder.encode(text).length > MAX_ENVELOPE) return false;
    try {
        const box: unknown = JSON.parse(text);
        return isObject(box) && Object.keys(box).length === FIELDS.length &&
            FIELDS.every((field) => Object.hasOwn(box, field)) &&
            text.replaceAll("\\/", "/") === JSON.stringify(box) &&
            box.format === "danplus-online-backup" && box.version === 1 &&
            (box.kdf === "PBKDF2WithHmacSHA256" || box.kdf === "PBKDF2WithHmacSHA1") &&
            box.iterations === 600_000 && base64Length(box.salt) === 16 &&
            base64Length(box.iv) === 12 && base64Length(box.data) > 16;
    } catch {
        return false;
    }
}

async function hash(text: string): Promise<string> {
    const digest = await crypto.subtle.digest("SHA-256", encoder.encode(text));
    return Array.from(new Uint8Array(digest), (byte) => byte.toString(16).padStart(2, "0")).join("");
}

async function identify(request: Request, deps: Dependencies): Promise<string> {
    const bearer = request.headers.get("Authorization") ?? "";
    if (!/^Bearer [\w.-]{1,4096}$/.test(bearer)) throw new Refusal(401, "sign_in");
    const headers = { Authorization: bearer, apikey: deps.nuvioKey, "Content-Type": "application/json" };
    const options = { headers, redirect: "error" as const, signal: AbortSignal.timeout(6000) };
    const userResponse = await deps.fetch(NUVIO + "/auth/v1/user", options);
    if (!userResponse.ok) throw new Refusal(userResponse.status < 500 ? 401 : 503, "identity_unavailable");
    const user: unknown = JSON.parse(await readText(userResponse, 32 * 1024));
    if (!isObject(user) || user.is_anonymous !== false || typeof user.id !== "string" || !UUID.test(user.id)) {
        throw new Refusal(401, "sign_in");
    }
    const ownerResponse = await deps.fetch(NUVIO + "/rest/v1/rpc/get_sync_owner", { ...options, method: "POST", body: "{}" });
    if (!ownerResponse.ok) throw new Refusal(503, "identity_unavailable");
    const owner: unknown = JSON.parse(await readText(ownerResponse, 1024));
    if (typeof owner !== "string" || owner.toLowerCase() !== user.id.toLowerCase()) throw new Refusal(403, "owner_required");
    return owner.toLowerCase();
}

async function rpc(deps: Dependencies, name: string, args: Json): Promise<unknown> {
    const response = await deps.fetch(LAB + "/rest/v1/rpc/danplus_backup_" + name, {
        method: "POST", body: JSON.stringify(args), redirect: "error", signal: AbortSignal.timeout(15000),
        headers: { Authorization: "Bearer " + deps.labKey, apikey: deps.labKey, "Content-Type": "application/json" }
    });
    if (!response.ok) throw new Refusal(503, "storage_unavailable");
    return JSON.parse(await readText(response, MAX_REPLY));
}

function reply(status: number, body: Json): Response {
    return Response.json(body, {
        status, headers: { "Cache-Control": "no-store", "X-Content-Type-Options": "nosniff" }
    });
}

export async function handle(request: Request, deps: Dependencies): Promise<Response> {
    try {
        if (deps.labUrl !== LAB || !deps.labKey || !deps.nuvioKey) throw new Refusal(503, "not_configured");
        const op = new URL(request.url).searchParams.get("op");
        const owner = await identify(request, deps);
        if (request.method === "POST" && op === "save") {
            const expected = request.headers.get("If-Match");
            const sha = request.headers.get("X-Backup-SHA256");
            if (!expected || (expected !== "none" && !UUID.test(expected)) || !sha || !SHA256.test(sha)) {
                throw new Refusal(400, "invalid_request");
            }
            const envelope = await readText(request, MAX_ENVELOPE).catch((error) => {
                if (error instanceof Refusal) throw error;
                throw new Refusal(400, "invalid_backup");
            });
            if (!validEnvelope(envelope) || await hash(envelope) !== sha) throw new Refusal(400, "invalid_backup");
            const saved = await rpc(deps, "save", {
                p_owner: owner, p_expected: expected === "none" ? null : expected, p_envelope: envelope, p_sha256: sha
            });
            if (saved === null) throw new Refusal(409, "revision_changed");
            if (!isObject(saved) || saved.sha256 !== sha) throw new Refusal(503, "storage_unavailable");
            return reply(200, { owner, backup: saved });
        }
        if (request.method === "GET" && (op === "meta" || op === "current" || op === "previous")) {
            const backup = await rpc(deps, "read", { p_owner: owner, p_slot: op });
            if (backup === null && op === "meta") return reply(200, { owner, backup });
            if (backup === null) throw new Refusal(404, "no_backup");
            if (!isObject(backup)) throw new Refusal(503, "storage_unavailable");
            if (op !== "meta" && (typeof backup.envelope !== "string" ||
                !validEnvelope(backup.envelope) || await hash(backup.envelope) !== backup.sha256)) {
                throw new Refusal(422, "damaged_backup");
            }
            return reply(200, { owner, backup });
        }
        throw new Refusal(400, "invalid_request");
    } catch (error) {
        return error instanceof Refusal ? reply(error.status, { error: error.code }) : reply(503, { error: "unavailable" });
    }
}

if (import.meta.main && typeof Deno !== "undefined") {
    Deno.serve((request) => handle(request, {
        fetch, labUrl: Deno.env.get("SUPABASE_URL") ?? "",
        labKey: Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "",
        nuvioKey: Deno.env.get("DANPLUS_NUVIO_PUBLISHABLE_KEY") ?? ""
    }));
}
