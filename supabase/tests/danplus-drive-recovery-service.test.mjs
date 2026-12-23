import assert from "node:assert/strict";
import { createCipheriv, createHash, pbkdf2Sync, randomBytes } from "node:crypto";
import { createServer } from "node:http";
import { once } from "node:events";
import { test } from "node:test";
import { DRIVE_FILE, PURPOSE } from "../lab/drive-recovery-authorization.ts";
import { emptyRecoveryState, handleDriveRecoveryLab, postgresRecoveryIndex,
    recordDriveRecoveryApproval, revokeDriveRecoveryDevice } from "../lab/drive-recovery-service.ts";

const encoder = new TextEncoder();
const owner = "11111111-1111-4111-8111-111111111111";
const digest = raw => createHash("sha256").update(raw).digest("hex");
const options = { name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" };
const [publisherKey, receiverKey, foreignKey] = await Promise.all(
    Array.from({ length: 3 }, () => crypto.subtle.generateKey(options, false, ["sign", "verify"])),
);

function seal(payload) {
    const salt = randomBytes(16);
    const iv = randomBytes(12);
    const key = pbkdf2Sync("485130927642", salt, 600_000, 32, "sha256");
    const cipher = createCipheriv("aes-256-gcm", key, iv);
    cipher.setAAD(Buffer.from("arc-backup-secrets-v1"));
    const encrypted = Buffer.concat([cipher.update(payload, "utf8"), cipher.final(), cipher.getAuthTag()]);
    return JSON.stringify({ format: "danplus-drive-recovery", version: 1, kdf: "PBKDF2WithHmacSHA256",
        iterations: 600_000, salt: salt.toString("base64"), iv: iv.toString("base64"), data: encrypted.toString("base64") });
}

async function lab(t) {
    const files = new Map();
    const googleLog = [];
    const profiles = new Set(["profile-b", "profile-a"]);
    const devices = new Map([
        ["pub", { publicKey: publisherKey.publicKey, google: { client: "app", scope: DRIVE_FILE, accessToken: "mock-pub" } }],
        ["recv", { publicKey: receiverKey.publicKey, google: { client: "app", scope: DRIVE_FILE, accessToken: "mock-recv" } }],
        ["foreign", { publicKey: foreignKey.publicKey, google: { client: "app", scope: DRIVE_FILE, accessToken: "mock-foreign" } }],
    ]);
    let clock = 1_800_000_000_000;
    let committed = emptyRecoveryState();
    let lock = Promise.resolve();
    const deps = {
        authenticate: async request => {
            const auth = request.headers.get("Authorization");
            if (auth === "Bearer synthetic-owner") return { owner, actor: owner };
            if (auth === "Bearer synthetic-delegate") return { owner, actor: "delegate" };
        },
        deviceKey: async (_, device) => devices.get(device)?.publicKey,
        googleGrant: async (_, device) => devices.get(device)?.google,
        ownedProfiles: async () => profiles,
        exclusive: postgresRecoveryIndex(action => {
            const result = lock.then(async () => {
                let locked = false;
                let row = structuredClone(committed);
                const response = await action({ query: async (sql, args) => {
                    assert.equal(args[0], owner);
                    if (sql.startsWith("insert ")) return { rows: [] };
                    if (sql.endsWith("for update")) {
                        locked = true;
                        return { rows: [{ state: structuredClone(row) }] };
                    }
                    assert.ok(locked && sql.startsWith("update "));
                    row = JSON.parse(args[1]);
                    return { rows: [] };
                } });
                committed = row;
                return response;
            });
            lock = result.catch(() => {});
            return result;
        }),
        googleFetch: async (href, request) => {
            const url = new URL(href);
            assert.equal(url.origin, "https://www.googleapis.com");
            assert.equal(request.redirect, "error");
            const bearer = request.headers.get("Authorization");
            googleLog.push([url.pathname, bearer]);
            if (url.pathname === "/drive/v3/about") {
                assert.equal(url.searchParams.get("fields"), "user(permissionId)");
                return Response.json({ user: { permissionId: bearer === "Bearer mock-foreign" ? "other" : "google-id" } });
            }
            assert.equal(bearer, "Bearer mock-pub");
            if (url.pathname === "/upload/drive/v3/files") {
                const body = request.body.split("\r\n");
                assert.equal(body[6], "");
                const file = "fixture-file-" + (files.size + 1);
                files.set(file, body[7]);
                return Response.json({ id: file });
            }
            const match = url.pathname.match(/^\/drive\/v3\/files\/([\w-]+)$/);
            assert.ok(match && url.search === "?alt=media");
            return files.has(match[1]) ? new Response(files.get(match[1])) : new Response(null, { status: 404 });
        },
        now: () => clock,
    };
    const server = createServer(async (request, response) => {
        const buffers = [];
        for await (const buffer of request) buffers.push(buffer);
        const result = await handleDriveRecoveryLab(new Request("http://127.0.0.1/recovery", {
            method: request.method, headers: request.headers, body: Buffer.concat(buffers),
        }), deps);
        response.writeHead(result.status, Object.fromEntries(result.headers));
        response.end(Buffer.from(await result.arrayBuffer()));
    });
    server.listen(0, "127.0.0.1");
    await once(server, "listening");
    t.after(() => new Promise(resolve => server.close(resolve)));
    const endpoint = "http://127.0.0.1:" + server.address().port;
    const keys = { pub: publisherKey, recv: receiverKey, foreign: foreignKey };

    async function signed(device, body, { key = keys[device], actor = "owner", now = clock } = {}) {
        const raw = JSON.stringify(body);
        const nonce = randomBytes(32).toString("base64url");
        const signature = await crypto.subtle.sign(options, key.privateKey, encoder.encode(
            [PURPOSE, device, now, nonce, raw].join("\n"),
        ));
        return {
            method: "POST", body: raw, headers: {
                Authorization: "Bearer synthetic-" + actor, "X-Recovery-Device": device, "X-Recovery-Time": String(now),
                "X-Recovery-Nonce": nonce, "X-Recovery-Proof": Buffer.from(signature).toString("base64url"),
            },
        };
    }
    async function send(request, expected = 200) {
        const response = await fetch(endpoint, request);
        if (Array.isArray(expected)) assert.ok(expected.includes(response.status), String(response.status));
        else assert.equal(response.status, expected);
        assert.equal(response.headers.get("Cache-Control"), "no-store");
        const json = await response.json();
        assert.doesNotMatch(JSON.stringify(json), /mock-pub|mock-recv|accessToken|refresh_token/);
        return json;
    }
    const call = async (device, body, code, changes) => send(await signed(device, body, changes), code);
    const interaction = actor => new Request("http://127.0.0.1/owner-portal", {
        headers: { Authorization: "Bearer synthetic-" + actor },
    });
    const approve = (device, role, { actor = "owner", scope = [...profiles], publisherDevice = "pub" } = {}) => recordDriveRecoveryApproval(
        interaction(actor), { purpose: PURPOSE, device, role, publisherDevice, profiles: scope, expiresAtMs: clock + 600_000 }, deps,
    );
    async function consent(device, role, code = 200) {
        const approval = await approve(device, role);
        const result = await call(device, { operation: "consent", purpose: PURPOSE, approval }, code);
        if (code === 200) {
            assert.match(result.receipt, /^[\w-]{43}$/);
            await call(device, { operation: "consent", purpose: PURPOSE, approval }, 403);
        }
        return result.receipt;
    }
    const revoke = (device, actor = "owner") => revokeDriveRecoveryDevice(interaction(actor), device, deps);
    return { files, googleLog, signed, send, call, consent, approve, revoke, devices, profiles, advance: ms => { clock += ms; } };
}

test("separate grants discover a confirmed immutable snapshot through the backend; receiver cannot publish", async t => {
    const fixture = await lab(t);
    const pub = await fixture.consent("pub", "PUBLISHER");
    const recv = await fixture.consent("recv", "RECEIVER");
    assert.notEqual(pub, recv);
    assert.deepEqual((await fixture.call("recv", { operation: "verify", receipt: recv })).profiles, ["profile-a", "profile-b"]);
    const envelope = seal("snapshot-fixture");
    const revision = digest(envelope);
    const candidate = { revision, expectedHead: null };
    const create = { operation: "create", receipt: pub, ...candidate, envelope };
    await fixture.call("pub", { ...create, envelope: "plaintext", revision: digest("plaintext") }, 400);
    await fixture.call("pub", create);
    await fixture.call("pub", create);
    assert.equal(fixture.files.size, 1);
    assert.deepEqual(await fixture.call("recv", { operation: "discover", receipt: recv }), { revision: null });
    await fixture.call("recv", { operation: "read", receipt: recv, revision }, 404);
    await fixture.call("recv", { ...create, receipt: recv }, 403);
    await fixture.call("recv", { operation: "confirm", receipt: recv, ...candidate }, 403);
    assert.deepEqual(await fixture.call("pub", { operation: "read", receipt: pub, revision }), { envelope });
    await fixture.call("pub", { operation: "confirm", receipt: pub, ...candidate });
    await fixture.call("pub", { operation: "confirm", receipt: pub, ...candidate });
    assert.deepEqual(await fixture.call("recv", { operation: "discover", receipt: recv }), { revision });
    assert.deepEqual(await fixture.call("recv", { operation: "read", receipt: recv, revision }), { envelope });
    assert.ok(fixture.googleLog.some(([p, b]) => p === "/drive/v3/about" && b === "Bearer mock-recv"));
});

test("competing confirmations serialize; readback failure leaves the old head visible", async t => {
    const fixture = await lab(t);
    const receipt = await fixture.consent("pub", "PUBLISHER");
    const first = seal("old-head");
    const revision = digest(first);
    await fixture.call("pub", { operation: "create", receipt, expectedHead: null, revision, envelope: first });
    await fixture.call("pub", { operation: "confirm", receipt, expectedHead: null, revision });
    const payloads = ["one", "two", "broken"].map(seal);
    const candidates = await Promise.all(payloads.map(async envelope => {
        const candidate = { receipt, expectedHead: revision, revision: digest(envelope) };
        await fixture.call("pub", { operation: "create", ...candidate, envelope });
        return candidate;
    }));
    const broken = [...fixture.files].find(([, body]) => body === payloads[2])[0];
    fixture.files.set(broken, "corrupted");
    await fixture.call("pub", { operation: "confirm", ...candidates[2] }, 502);
    assert.equal((await fixture.call("pub", { operation: "discover", receipt })).revision, revision);
    const requests = await Promise.all(candidates.slice(0, 2).map(candidate =>
        fixture.signed("pub", { operation: "confirm", ...candidate }),
    ));
    const results = await Promise.all(requests.map(request => fixture.send(request, [200, 409])));
    assert.equal(results.filter(result => result.ok === true).length, 1);
    const head = (await fixture.call("pub", { operation: "discover", receipt })).revision;
    assert.ok(candidates.slice(0, 2).some(candidate => candidate.revision === head));
});

test("refuses delegation, foreign permissionId, wrong key, replay, stale signatures and revoked scope", async t => {
    const fixture = await lab(t);
    const pub = await fixture.consent("pub", "PUBLISHER");
    const previous = await fixture.consent("recv", "RECEIVER");
    await fixture.consent("foreign", "RECEIVER", 403);
    await assert.rejects(fixture.approve("recv", "RECEIVER", { scope: ["not-owned"] }), { status: 403 });
    await assert.rejects(fixture.approve("recv", "RECEIVER", { actor: "delegate" }), { status: 403 });
    const approval = await fixture.approve("recv", "RECEIVER");
    await fixture.call("pub", { operation: "consent", purpose: PURPOSE, approval }, 403);
    const { receipt: recv } = await fixture.call("recv", { operation: "consent", purpose: PURPOSE, approval }, 200);
    await fixture.call("recv", { operation: "discover", receipt: previous }, 403);
    const read = { operation: "discover", receipt: recv };
    await fixture.call("recv", read, 403, { actor: "delegate" });
    await fixture.call("recv", read, 403, { key: publisherKey });
    await fixture.call("pub", read, 403);
    const request = await fixture.signed("recv", read);
    await fixture.send({ ...request, body: JSON.stringify({ operation: "revoke", receipt: recv }) }, 403);
    await fixture.send(request);
    await fixture.send(request, 403);
    fixture.advance(61_000);
    await fixture.send(request, 403);
    fixture.profiles.delete("profile-b");
    await fixture.call("recv", read, 403);
    fixture.profiles.add("profile-b");
    delete fixture.devices.get("pub").google;
    await fixture.call("pub", { operation: "revoke", receipt: pub });
    await fixture.call("recv", read, 403);
    await fixture.call("recv", { operation: "revoke", receipt: recv });
    await fixture.call("recv", read, 403);
});

test("installation roles are exclusive and owner revocation invalidates receipts and pending approvals", async t => {
    const fixture = await lab(t);
    const pub = await fixture.consent("pub", "PUBLISHER");
    const recv = await fixture.consent("recv", "RECEIVER");
    await assert.rejects(fixture.approve("pub", "RECEIVER"), { status: 403 });
    const crossScope = await fixture.approve("recv", "PUBLISHER", { publisherDevice: "recv", scope: ["profile-a"] });
    await fixture.call("recv", { operation: "consent", purpose: PURPOSE, approval: crossScope }, 409);
    const pending = await fixture.approve("recv", "RECEIVER");
    await assert.rejects(fixture.revoke("recv", "delegate"), { status: 403 });
    await fixture.call("recv", { operation: "discover", receipt: recv });
    await fixture.revoke("recv");
    await fixture.call("recv", { operation: "consent", purpose: PURPOSE, approval: pending }, 403);
    await fixture.call("recv", { operation: "create", receipt: recv }, 403);
    await fixture.call("recv", { operation: "confirm", receipt: recv }, 403);
    await fixture.call("recv", { operation: "discover", receipt: recv }, 403);
    await fixture.call("pub", { operation: "discover", receipt: pub });
    assert.equal(fixture.files.size, 0);
});
