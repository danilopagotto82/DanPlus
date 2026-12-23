import assert from "node:assert/strict";
import { createCipheriv, createDecipheriv, createHash, pbkdf2Sync } from "node:crypto";
import { readFileSync } from "node:fs";
import { pathToFileURL } from "node:url";
import { test } from "node:test";
import { handle, MAX_ENVELOPE } from "../lab/online-backup/supabase/functions/danplus-online-backup/index.ts";

const LAB = "https://thqbxidirbqvbtbfaudc.supabase.co";
const NUVIO = "https://api.nuvio.tv";
const A = "a0000000-0000-0000-0000-000000000001";
const B = "b0000000-0000-0000-0000-000000000002";
const PIN = "942681035724";
const aad = Buffer.from("arc-backup-secrets-v1");
const salt = Buffer.from("0123456789abcdef");
const iv = Buffer.from("123456789abc");
const digest = (text) => createHash("sha256").update(text).digest("hex");
const key = (pin, s) => pbkdf2Sync(pin, s, 600_000, 32, "sha256");

function seal(plain, sequence) {
    const nonce = Buffer.from(iv);
    nonce[0] = sequence;
    const cipher = createCipheriv("aes-256-gcm", key(PIN, salt), nonce).setAAD(aad);
    const data = Buffer.concat([cipher.update(plain), cipher.final(), cipher.getAuthTag()]);
    return JSON.stringify({
        format: "danplus-online-backup", version: 1, kdf: "PBKDF2WithHmacSHA256", iterations: 600000,
        salt: salt.toString("base64"), iv: nonce.toString("base64"), data: data.toString("base64")
    });
}

function open(envelope, pin) {
    const box = JSON.parse(envelope);
    const data = Buffer.from(box.data, "base64");
    const cipher = createDecipheriv("aes-256-gcm", key(pin, Buffer.from(box.salt, "base64")), Buffer.from(box.iv, "base64"))
        .setAAD(aad).setAuthTag(data.subarray(-16));
    return Buffer.concat([cipher.update(data.subarray(0, -16)), cipher.final()]).toString();
}

const one = seal('{"sample":"portable-key"}', 1);
const two = seal('{"sample":"new-portable-key"}', 2);
const three = seal('{"sample":"third-portable-key"}', 3);

function fixture(store, overrides = {}) {
    return {
        labUrl: LAB, labKey: "fixture-service-role", nuvioKey: "fixture-publishable", ...overrides,
        fetch: async (url, options) => {
            assert.equal(options.redirect, "error");
            if (url.startsWith(NUVIO + "/")) {
                assert.equal(options.headers.apikey, "fixture-publishable");
                const suffix = url.slice(NUVIO.length);
                const token = options.headers.Authorization;
                const actor = token === "Bearer B" ? B : A;
                if (suffix === "/auth/v1/user") {
                    if (token === "Bearer invalid") return new Response(null, { status: 401 });
                    return Response.json({ id: actor, is_anonymous: token === "Bearer anonymous" });
                }
                assert.equal(suffix, "/rest/v1/rpc/get_sync_owner");
                if (token === "Bearer broker-down") throw new Error("fixture outage");
                return Response.json(token === "Bearer delegated" ? B : actor);
            }
            assert.ok(url.startsWith(LAB + "/rest/v1/rpc/danplus_backup_"));
            assert.equal(options.headers.Authorization, "Bearer fixture-service-role");
            return Response.json(await store(url.split("_").at(-1), JSON.parse(options.body)));
        }
    };
}

function request(deps, op, { token = "A", envelope, expected = "none", hash, query = "" } = {}) {
    const headers = new Headers(token ? { Authorization: "Bearer " + token } : {});
    if (op === "save") {
        headers.set("If-Match", expected);
        headers.set("X-Backup-SHA256", hash ?? digest(envelope));
    }
    return handle(new Request(LAB + "/functions/v1/danplus-online-backup?op=" + op + query, {
        method: op === "save" ? "POST" : "GET", headers, body: envelope
    }), deps);
}

test("each operation verifies a non-anonymous owner through fixed origins and fails closed", async () => {
    const never = () => assert.fail("denied requests must never reach storage");
    for (const op of ["meta", "current", "previous", "save"]) {
        for (const [token, status] of [[null, 401], ["invalid", 401], ["anonymous", 401], ["delegated", 403], ["broker-down", 503]]) {
            const result = await request(fixture(never), op, { token, envelope: op === "save" ? one : undefined });
            assert.equal(result.status, status, `${op} ${token}`);
            assert.equal(result.headers.get("cache-control"), "no-store");
        }
    }
    assert.equal((await request(fixture(never, { labUrl: "https://unexpected.invalid" }), "meta")).status, 503);
    let calls = 0;
    const allowed = fixture((_op, args) => {
        calls++;
        assert.deepEqual(args, { p_owner: A, p_slot: "meta" });
        return null;
    });
    assert.deepEqual(await (await request(allowed, "meta", { query: "&owner=" + B })).json(), { owner: A, backup: null });
    assert.equal(calls, 1);
});

test("invalid envelope, size and hash fail before commit and corrupt readback is refused", async () => {
    const never = () => assert.fail("invalid input must never reach storage");
    for (const envelope of ["", "{}", one.replace('"version":1', '"version":1,"version":1'), one.replace(/"data":"[^"]+"/, '"data":"AAAA"')]) {
        assert.equal((await request(fixture(never), "save", { envelope })).status, 400);
    }
    assert.equal((await request(fixture(never), "save", { envelope: one, hash: digest(two) })).status, 400);
    assert.equal((await request(fixture(never), "save", { envelope: "x".repeat(MAX_ENVELOPE + 1) })).status, 413);
    const corrupt = fixture(() => ({ envelope: two, sha256: digest(one) }));
    assert.equal((await request(corrupt, "current")).status, 422);
    assert.throws(() => open(one, "000000000000"));
    assert.throws(() => open(JSON.stringify({ ...JSON.parse(one), data: JSON.parse(two).data }), PIN));
    assert.equal(open(one, PIN), '{"sample":"portable-key"}');
});

test("LAB SQL and Edge retain current and previous per owner across failed writes and racing saves", {
    skip: !process.env.DANPLUS_PGLITE_ENTRY && "set DANPLUS_PGLITE_ENTRY to the local PGlite 0.3.14 dist/index.js"
}, async () => {
    const { PGlite } = await import(pathToFileURL(process.env.DANPLUS_PGLITE_ENTRY).href);
    const db = new PGlite();
    const migration = (file) => readFileSync(new URL("../lab/" + file, import.meta.url), "utf8");
    try {
        await db.exec("create role anon; create role authenticated; create role service_role bypassrls");
        await db.exec(migration("online-backup.sql"));
        await db.exec(migration("online-backup-capacity-16mib.sql"));
        for (const role of ["anon", "authenticated"]) {
            await db.exec("set role " + role);
            await assert.rejects(db.query("select * from danplus_backup_lab.revisions"), /permission denied/);
            await assert.rejects(db.query("select public.danplus_backup_read($1, 'meta')", [A]), /permission denied/);
            await assert.rejects(db.query("select public.danplus_backup_save($1, null, 'x', 'y')", [A]), /permission denied/);
        }
        await db.exec("set role service_role");
        let offline = false;
        const deps = fixture(async (op, args) => {
            if (op === "save" && offline) throw new Error("fixture storage outage");
            const params = op === "save" ? [args.p_owner, args.p_expected, args.p_envelope, args.p_sha256]
                : [args.p_owner, args.p_slot];
            const placeholders = params.map((_, i) => "$" + (i + 1)).join(",");
            return (await db.query(`select public.danplus_backup_${op}(${placeholders}) as value`, params)).rows[0].value;
        });
        const status = async (op, opts) => (await request(deps, op, opts)).status;
        const read = async (op, opts) => (await (await request(deps, op, opts)).json()).backup;
        assert.equal(await status("current"), 404);
        assert.equal(await status("save", { envelope: one }), 200);
        const first = await read("meta");
        assert.equal(await read("meta", { token: "B" }), null);
        assert.equal(await status("current", { token: "B", query: "&owner=" + A }), 404);
        assert.equal(await status("save", { token: "B", envelope: three }), 200);
        assert.equal(await status("save", { envelope: two }), 409);
        offline = true;
        assert.equal(await status("save", { envelope: two, expected: first.revision }), 503);
        assert.equal((await read("meta")).revision, first.revision);
        await assert.rejects(db.query("select public.danplus_backup_save($1, $2, $3, $4)",
            [A, first.revision, two, digest(three)]), /check constraint/);
        assert.equal((await read("meta")).revision, first.revision);
        offline = false;
        const results = await Promise.all([two, three].map((envelope) => status("save", { envelope, expected: first.revision })));
        assert.deepEqual(results.sort(), [200, 409]);
        const current = await read("current");
        assert.equal(digest(current.envelope), current.sha256);
        assert.equal((await read("previous")).revision, first.revision);
        // A fresh client has only the same account session and PIN.
        const recovered = await read("previous");
        assert.equal(open(recovered.envelope, PIN), '{"sample":"portable-key"}');
        assert.equal((await read("current", { token: "B" })).envelope, three);
        assert.equal(await status("save", { envelope: one, expected: current.revision }), 200);
        assert.equal((await read("previous")).revision, current.revision);
        // Real AES-GCM fixture near the full encrypted 16 MiB ceiling.
        const large = seal(JSON.stringify({ sample: "x".repeat(MAX_ENVELOPE / 4 * 3 - 1024) }), 4);
        assert.ok(Buffer.byteLength(large) > MAX_ENVELOPE - 4096 && Buffer.byteLength(large) <= MAX_ENVELOPE);
        const beforeLarge = await read("meta");
        assert.equal(await status("save", { envelope: large, expected: beforeLarge.revision }), 200);
        const largeRead = await read("current");
        assert.equal(largeRead.envelope, large);
        assert.equal((await read("previous")).revision, beforeLarge.revision);
        assert.equal(await status("save", { envelope: large, expected: largeRead.revision }), 200);
        assert.equal((await read("previous")).envelope, large);
        assert.equal((await read("current", { token: "B" })).envelope, three);
        await db.exec("reset role");
        await db.exec(migration("online-backup.rollback.sql"));
        assert.equal((await db.query("select to_regnamespace('danplus_backup_lab') as name")).rows[0].name, null);
        assert.equal((await db.query("select to_regprocedure('public.danplus_backup_read(uuid,text)') as name")).rows[0].name, null);
    } finally {
        await db.close();
    }
});
