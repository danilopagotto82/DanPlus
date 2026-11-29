// Local contract only. This module has no deployed entry point or default upstream dependencies.
import { authorizeDriveRecovery, DRIVE_FILE, PURPOSE } from "./drive-recovery-authorization.ts";
import type { Consent, Identity, Role } from "./drive-recovery-authorization.ts";

const limit = 24 * 1024 * 1024;
const windowMs = 60_000;
const encoder = new TextEncoder();
const revisionId = /^[0-9a-f]{64}$/;
const opaque = /^[A-Za-z0-9_-]{43}$/;
const fileId = /^[A-Za-z0-9_-]{1,256}$/;
const base64 = /^[A-Za-z0-9+/]+={0,2}$/;

type Owner = { actor: string; owner: string };
type GoogleGrant = { client: string; scope: string; accessToken: string };
type PendingApproval = { consent: Consent; redeemUntil: number };
type Candidate = { file: string; parent: string | null; receiptHash: string; confirmed: boolean };
type Index = { head: string | null; publisherDevice: string; candidates: Record<string, Candidate> };
export type RecoveryState = {
    nonces: Record<string, number>;
    approvals: Record<string, PendingApproval>;
    grants: Record<string, Consent>;
    indexes: Record<string, Index>;
};

export const emptyRecoveryState = (): RecoveryState => ({ nonces: {}, approvals: {}, grants: {}, indexes: {} });

type Transaction = {
    query<Row>(sql: string, parameters: readonly string[]): Promise<{ rows: Row[] }>;
};

// The driver must hold the same connection until commit and roll back a thrown action.
export function postgresRecoveryIndex(
    transaction: <T>(action: (tx: Transaction) => Promise<T>) => Promise<T>,
) {
    return <T>(owner: string, action: (state: RecoveryState) => Promise<T>) => transaction(async tx => {
        await tx.query(
            "insert into danplus_recovery_lab.owner_state (owner_id, state) values ($1, $2) on conflict do nothing",
            [owner, JSON.stringify(emptyRecoveryState())],
        );
        const { rows } = await tx.query<{ state: RecoveryState }>(
            "select state from danplus_recovery_lab.owner_state where owner_id = $1 for update", [owner],
        );
        if (rows.length !== 1) throw new Error("Recovery index unavailable");
        const state = rows[0].state;
        const result = await action(state);
        await tx.query("update danplus_recovery_lab.owner_state set state = $2 where owner_id = $1", [owner, JSON.stringify(state)]);
        return result;
    });
}

type Dependencies = {
    // Use the broker's verified session and effective-owner lookup. The owner cannot be supplied by the client.
    authenticate: (request: Request) => Promise<Owner | undefined>;
    // Server-enrolled installation key and server-held OAuth grant. Never derive either from request claims.
    deviceKey: (owner: string, device: string) => Promise<CryptoKey | undefined>;
    googleGrant: (owner: string, device: string) => Promise<GoogleGrant | undefined>;
    ownedProfiles: (owner: string) => Promise<ReadonlySet<string>>;
    // One database transaction per owner. Lock and read state, run action, persist it, then commit.
    // No result may leave the backend until commit succeeds.
    exclusive: <T>(owner: string, action: (state: RecoveryState) => Promise<T>) => Promise<T>;
    googleFetch: typeof fetch;
    now: () => number;
};

class Refusal extends Error {
    readonly status: number;
    constructor(status: number) {
        super("Recovery request refused");
        this.status = status;
    }
}

function requireCondition(ok: unknown, status = 400): asserts ok {
    if (!ok) throw new Refusal(status);
}

async function digest(text: string) {
    const bytes = await crypto.subtle.digest("SHA-256", encoder.encode(text));
    return Array.from(new Uint8Array(bytes), byte => byte.toString(16).padStart(2, "0")).join("");
}

function base64url(bytes: Uint8Array) {
    return btoa(String.fromCharCode(...bytes)).replaceAll("+", "-").replaceAll("/", "_").replace(/=+$/, "");
}

function fromBase64url(text: string) {
    return Uint8Array.from(atob(text.replaceAll("-", "+").replaceAll("_", "/")), char => char.charCodeAt(0));
}

async function boundedText(message: Request | Response, max: number): Promise<string> {
    const stream = message.body?.getReader();
    requireCondition(stream);
    const decoder = new TextDecoder("utf-8", { fatal: true });
    let size = 0;
    let text = "";
    try {
        for (;;) {
            const chunk = await stream.read();
            if (chunk.done) return text + decoder.decode();
            size += chunk.value.byteLength;
            requireCondition(size <= max, 413);
            text += decoder.decode(chunk.value, { stream: true });
        }
    } finally {
        await stream.cancel().catch(() => undefined);
        stream.releaseLock();
    }
}

function reply(data: unknown, status = 200) {
    return Response.json(data, { status, headers: { "Cache-Control": "no-store", "X-Content-Type-Options": "nosniff" } });
}

async function google(deps: Dependencies, grant: GoogleGrant, path: string, request: RequestInit = {}) {
    requireCondition(grant.scope === DRIVE_FILE && grant.client && grant.accessToken, 403);
    const headers = new Headers(request.headers);
    headers.set("Authorization", "Bearer " + grant.accessToken);
    const response = await deps.googleFetch("https://www.googleapis.com" + path, {
        ...request, headers, redirect: "error", signal: AbortSignal.timeout(20_000),
    });
    requireCondition(response.ok, 502);
    return response;
}

async function permissionId(deps: Dependencies, grant: GoogleGrant): Promise<string> {
    const about = await google(deps, grant, "/drive/v3/about?fields=user(permissionId)");
    const value: unknown = JSON.parse(await boundedText(about, 16_384)).user?.permissionId;
    requireCondition(typeof value === "string" && value.trim() && value.length <= 256, 502);
    return value;
}

async function namespace(consent: Consent) {
    return digest([PURPOSE, consent.identity.owner, consent.identity.googleAccount,
        consent.identity.oauthClient, ...[...consent.profiles].sort()].map(value => `${value.length}:${value}`).join(""));
}

function sameIdentity(left: Identity, right: Identity): boolean {
    return left.actor === right.actor && left.owner === right.owner && left.device === right.device &&
        left.googleAccount === right.googleAccount && left.oauthClient === right.oauthClient && left.oauthScope === right.oauthScope;
}

/** Revokes both redeemed receipts and outstanding pairing codes for an installation. */
export async function revokeDriveRecoveryDevice(
    ownerInteraction: Request, device: string, deps: Dependencies,
): Promise<void> {
    const owner = await deps.authenticate(ownerInteraction);
    requireCondition(owner?.owner && owner.actor === owner.owner && fileId.test(device), 403);
    await deps.exclusive(owner.owner, async state => {
        for (const [key, pending] of Object.entries(state.approvals)) {
            if (pending.consent.identity.device === device) delete state.approvals[key];
        }
        for (const [key, grant] of Object.entries(state.grants)) {
            if (grant.identity.device === device) delete state.grants[key];
        }
    });
}

/** Server-only entry for the owner's explicit, authenticated confirmation in the pairing UI. */
export async function recordDriveRecoveryApproval(
    ownerInteraction: Request,
    choice: { purpose: string; device: string; profiles: string[]; role: Role; publisherDevice: string; expiresAtMs: number },
    deps: Dependencies,
): Promise<string> {
    const owner = await deps.authenticate(ownerInteraction);
    requireCondition(owner?.owner && owner.actor === owner.owner && choice.purpose === PURPOSE && fileId.test(choice.device), 403);
    requireCondition(await deps.deviceKey(owner.owner, choice.device), 403);
    const google = await deps.googleGrant(owner.owner, choice.device);
    requireCondition(google, 403);
    const identity: Identity = { ...owner, device: choice.device, oauthClient: google.client,
        oauthScope: DRIVE_FILE, googleAccount: await permissionId(deps, google) };
    const consent = { purpose: choice.purpose, identity, profiles: choice.profiles,
        role: choice.role, publisherDevice: choice.publisherDevice, expiresAtMs: choice.expiresAtMs };
    const code = base64url(crypto.getRandomValues(new Uint8Array(32)));
    const approved = await authorizeDriveRecovery(code, choice.role === "PUBLISHER" ? "create" : "read", {
        confirmed: async () => consent, identity: async () => identity, ownedProfiles: deps.ownedProfiles, now: deps.now,
    });
    const now = deps.now();
    requireCondition(approved && approved.expiresAtMs <= now + 30 * 86_400_000, 403);
    return deps.exclusive(owner.owner, async state => {
        for (const [id, pending] of Object.entries(state.approvals)) if (pending.redeemUntil <= now) delete state.approvals[id];
        state.approvals[await digest(code)] = { consent: approved, redeemUntil: Math.min(now + 300_000, approved.expiresAtMs) };
        return code;
    });
}

async function upload(deps: Dependencies, grant: GoogleGrant, revision: string, envelope: string) {
    const boundary = "danplus-" + base64url(crypto.getRandomValues(new Uint8Array(24)));
    const body = [
        "--" + boundary, "Content-Type: application/json; charset=UTF-8", "",
        JSON.stringify({ name: revision + ".danplus-recovery", mimeType: "application/octet-stream" }),
        "--" + boundary, "Content-Type: application/octet-stream", "", envelope, "--" + boundary + "--", "",
    ].join("\r\n");
    const response = await google(deps, grant, "/upload/drive/v3/files?uploadType=multipart&fields=id", {
        method: "POST", body, headers: { "Content-Type": `multipart/related; boundary=${boundary}` },
    });
    const id: unknown = JSON.parse(await boundedText(response, 16_384)).id;
    requireCondition(typeof id === "string" && fileId.test(id), 502);
    return id;
}

async function readCandidate(deps: Dependencies, grant: GoogleGrant, candidate: Candidate, revision: string) {
    requireCondition(fileId.test(candidate.file), 502);
    const response = await google(deps, grant, "/drive/v3/files/" + candidate.file + "?alt=media");
    const envelope = await boundedText(response, limit);
    requireCondition(await digest(envelope) === revision, 502);
    return envelope;
}

// The backend can check the wire format. Authentication and decryption require the owner's PIN on Android.
function isSealedEnvelope(text: string): boolean {
    const file = JSON.parse(text);
    if (!file || JSON.stringify(file) !== text.replaceAll("\\/", "/") || Object.keys(file).length !== 7 ||
        file.format !== "danplus-drive-recovery" || file.version !== 1 ||
        !["PBKDF2WithHmacSHA256", "PBKDF2WithHmacSHA1"].includes(file.kdf) ||
        !Number.isInteger(file.iterations) || file.iterations < 600_000 || file.iterations > 2_000_000) return false;
    return typeof file.salt === "string" && /^[A-Za-z0-9+/]{22}==$/.test(file.salt) &&
        typeof file.iv === "string" && /^[A-Za-z0-9+/]{16}$/.test(file.iv) &&
        typeof file.data === "string" && file.data.length >= 24 && file.data.length % 4 === 0 && base64.test(file.data);
}

export async function handleDriveRecoveryLab(request: Request, deps: Dependencies): Promise<Response> {
    try {
        requireCondition(request.method === "POST", 405);
        const owner = await deps.authenticate(request);
        requireCondition(owner?.owner && owner.actor === owner.owner, 403);
        const device = request.headers.get("X-Recovery-Device") ?? "";
        const nonce = request.headers.get("X-Recovery-Nonce") ?? "";
        const timestamp = request.headers.get("X-Recovery-Time") ?? "";
        const signature = request.headers.get("X-Recovery-Proof") ?? "";
        requireCondition(opaque.test(nonce) && device.length <= 256 && fileId.test(device) &&
            /^\d{1,16}$/.test(timestamp) && Math.abs(deps.now() - Number(timestamp)) < windowMs &&
            /^[A-Za-z0-9_-]{342}$/.test(signature), 403);
        const publicKey = await deps.deviceKey(owner.owner, device);
        requireCondition(publicKey, 403);
        const raw = await boundedText(request, limit + 16_384);
        requireCondition(await crypto.subtle.verify("RSASSA-PKCS1-v1_5", publicKey,
            fromBase64url(signature), encoder.encode([PURPOSE, device, timestamp, nonce, raw].join("\n"))), 403);
        const body = JSON.parse(raw);
        requireCondition(body && typeof body === "object" && !Array.isArray(body));
        const operation = body.operation;
        requireCondition(["consent", "verify", "revoke", "discover", "read", "create", "confirm"].includes(operation));
        const nonceHash = await digest(device + ":" + nonce);
        return await deps.exclusive(owner.owner, async state => {
            const now = deps.now();
            requireCondition(Math.abs(now - Number(timestamp)) < windowMs && !state.nonces[nonceHash], 403);
            for (const [key, until] of Object.entries(state.nonces)) if (until <= now) delete state.nonces[key];
            state.nonces[nonceHash] = Number(timestamp) + windowMs;
            try {
                if (operation === "revoke") {
                    requireCondition(typeof body.receipt === "string" && opaque.test(body.receipt), 403);
                    const receiptHash = await digest(body.receipt);
                    const grant = state.grants[receiptHash];
                    requireCondition(grant?.identity.device === device && grant.identity.owner === owner.owner, 403);
                    delete state.grants[receiptHash];
                    return reply({ revoked: true });
                }
                const currentGrant = await deps.googleGrant(owner.owner, device);
                requireCondition(currentGrant, 403);
                const verifiedIdentity: Identity = { ...owner, device, oauthClient: currentGrant.client,
                    oauthScope: DRIVE_FILE, googleAccount: await permissionId(deps, currentGrant) };
                if (operation === "consent") {
                    requireCondition(body.purpose === PURPOSE && typeof body.approval === "string" && opaque.test(body.approval));
                    const approvalHash = await digest(body.approval);
                    const pending = state.approvals[approvalHash];
                    requireCondition(pending && pending.redeemUntil > now && sameIdentity(pending.consent.identity, verifiedIdentity), 403);
                    delete state.approvals[approvalHash];
                    const receipt = base64url(crypto.getRandomValues(new Uint8Array(32)));
                    const consent = await authorizeDriveRecovery(receipt, pending.consent.role === "PUBLISHER" ? "create" : "read", {
                        confirmed: async () => pending.consent, identity: async () => verifiedIdentity,
                        ownedProfiles: deps.ownedProfiles, now: deps.now,
                    });
                    requireCondition(consent, 403);
                    requireCondition(!Object.values(state.grants).some(grant =>
                        grant.identity.device === device && grant.expiresAtMs > now && grant.role !== consent.role), 409);
                    const scope = await namespace(consent);
                    const index = state.indexes[scope];
                    if (consent.role === "PUBLISHER") {
                        requireCondition(!index || index.publisherDevice === device, 409);
                        state.indexes[scope] ??= { head: null, publisherDevice: device, candidates: {} };
                    } else {
                        requireCondition(index?.publisherDevice === consent.publisherDevice &&
                            await livePublisher(state, consent, deps), 403);
                    }
                    // Renewal replaces only the receipt for this installation and scope.
                    for (const [key, old] of Object.entries(state.grants)) {
                        if (old.identity.device === device && await namespace(old) === scope) delete state.grants[key];
                    }
                    state.grants[await digest(receipt)] = consent;
                    return reply({ receipt });
                }
                requireCondition(typeof body.receipt === "string" && opaque.test(body.receipt), 403);
                const receiptHash = await digest(body.receipt);
                const grant = state.grants[receiptHash];
                const consent = await authorizeDriveRecovery(body.receipt, operation === "verify" ? "read" : operation, {
                    confirmed: async () => grant, identity: async () => verifiedIdentity, ownedProfiles: deps.ownedProfiles, now: deps.now,
                });
                requireCondition(consent, 403);
                const index = state.indexes[await namespace(consent)];
                requireCondition(index?.publisherDevice === consent.publisherDevice, 403);
                const publisher = consent.role === "PUBLISHER" ? currentGrant : await livePublisher(state, consent, deps);
                requireCondition(publisher, 403);
                if (operation === "verify") return reply(consent);
                if (operation === "discover") return reply({ revision: index.head });

                const revision = body.revision;
                requireCondition(typeof revision === "string" && revisionId.test(revision));
                const candidate = index.candidates[revision];
                if (operation === "read") {
                    requireCondition(candidate?.confirmed || candidate?.receiptHash === receiptHash, 404);
                    return reply({ envelope: await readCandidate(deps, publisher, candidate, revision) });
                }
                const parent = body.expectedHead;
                requireCondition(parent === null || (typeof parent === "string" && revisionId.test(parent)));
                if (operation === "confirm" && candidate?.confirmed && index.head === revision &&
                    candidate.parent === parent && candidate.receiptHash === receiptHash) return reply({ ok: true });
                requireCondition(index.head === parent, 409);
                if (operation === "create") {
                    requireCondition(typeof body.envelope === "string" && encoder.encode(body.envelope).byteLength <= limit &&
                        isSealedEnvelope(body.envelope) && await digest(body.envelope) === revision);
                    if (!candidate) {
                        const file = await upload(deps, publisher, revision, body.envelope);
                        index.candidates[revision] = { file, parent, receiptHash, confirmed: false };
                    } else requireCondition(candidate.parent === parent && candidate.receiptHash === receiptHash, 409);
                    return reply({ ok: true });
                }
                requireCondition(candidate && candidate.parent === parent && candidate.receiptHash === receiptHash && !candidate.confirmed, 409);
                await readCandidate(deps, publisher, candidate, revision);
                requireCondition(consent.expiresAtMs > deps.now(), 403);
                candidate.confirmed = true;
                index.head = revision;
                return reply({ ok: true });
            } catch (error) {
                if (error instanceof Refusal) return reply({ error: "recovery_refused" }, error.status);
                throw error;
            }
        });
    } catch (error) {
        const status = error instanceof Refusal ? error.status : error instanceof SyntaxError ? 400 : 503;
        return reply({ error: "recovery_unavailable" }, status);
    }
}

async function livePublisher(state: RecoveryState, receiver: Consent, deps: Dependencies): Promise<GoogleGrant | undefined> {
    const scope = await namespace(receiver);
    for (const grant of Object.values(state.grants)) {
        if (grant.role !== "PUBLISHER" || grant.identity.device !== receiver.publisherDevice ||
            grant.expiresAtMs <= deps.now() || await namespace(grant) !== scope) continue;
        if (!await deps.deviceKey(grant.identity.owner, grant.identity.device)) continue;
        const publisher = await deps.googleGrant(grant.identity.owner, grant.identity.device);
        if (publisher?.client === grant.identity.oauthClient &&
            await permissionId(deps, publisher) === grant.identity.googleAccount && grant.expiresAtMs > deps.now()) return publisher;
    }
}
