import assert from "node:assert/strict";
import { createCipheriv, createDecipheriv, createHash, pbkdf2Sync } from "node:crypto";
import { readFileSync } from "node:fs";
import { pathToFileURL } from "node:url";
import { test } from "node:test";
import { handle, MAX_ENVELOPE } from "../lab/individual-backup/supabase/functions/danplus-individual-backup/index.ts";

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


const P = "c0000000-0000-0000-0000-000000000003";
const Q = "d0000000-0000-0000-0000-000000000004";
const R = "e0000000-0000-0000-0000-000000000005";
const L = "f0000000-0000-0000-0000-000000000006";
function fixture(store, options = {}) {
    let profileReads = 0;
    return { labUrl: LAB, labKey: "fixture-service-role", nuvioKey: "fixture-publishable",
        fetch: async (url, init) => {
            const token = init.headers.Authorization;
            const actor = token === "Bearer B" ? B : A;
            if (url === NUVIO + "/auth/v1/user") {
                if (token === "Bearer invalid") return new Response(null, {status: 401});
                return Response.json({id: actor, is_anonymous: token === "Bearer anonymous"});
            }
            if (url === NUVIO + "/rest/v1/rpc/get_sync_owner") return Response.json(token === "Bearer delegated" ? B : actor);
            if (url === NUVIO + "/rest/v1/rpc/sync_pull_profiles") {
                if (options.down) throw Error("fixture unavailable");
                profileReads++;
                const row = (id, index, pin_enabled = false) => ({id, user_id: actor, profile_index: index, pin_enabled});
                const rows = actor === A ? [row(P,1,options.lockOnSave && profileReads > 1 ? true : false),row(Q,2),row(L,3,true)] : [row(R,1)];
                if (options.duplicate) rows.push(rows[0]);
                return Response.json(rows);
            }
            assert.ok(url.startsWith(LAB + "/rest/v1/rpc/danplus_individual_backup_"));
            assert.equal(token, "Bearer fixture-service-role");
            return Response.json(await store(url.split("_").at(-1), JSON.parse(init.body)));
        }};
}
function request(deps, op, {token = "A", profile = P, envelope, expected = "none", hash} = {}) {
    const headers = new Headers({Authorization: "Bearer " + token});
    if (profile !== null) headers.set("X-Backup-Profile", profile);
    if (op === "save") {
        headers.set("If-Match", expected);
        headers.set("X-Backup-SHA256", hash ?? digest(envelope));
    }
    return handle(new Request(LAB + "/functions/v1/danplus-individual-backup?op=" + op + "&owner=" + B, {
        method: op === "save" ? "POST" : "GET", headers, body: envelope
    }), deps);
}
test("individual owner, stable profile, locked or ambiguous identities and upstream outage", async () => {
    const never = () => assert.fail("denied request reached storage");
    for (const [opts,status] of [[{profile:null},400],[{profile:R},403],[{profile:L},403],
        [{token:"B"},403],[{token:"delegated"},403],[{token:"anonymous"},401],[{token:"invalid"},401]]) {
        assert.equal((await request(fixture(never),"meta",opts)).status,status);
    }
    assert.equal((await request(fixture(never,{duplicate:true}),"meta")).status,503);
    assert.equal((await request(fixture(never,{down:true}),"meta")).status,503);
    assert.equal((await request(fixture(never,{lockOnSave:true}),"save",{envelope:one})).status,403);
    const ok = fixture((op,args) => {assert.equal(op,"read");assert.deepEqual(args,{p_owner:A,p_profile:Q,p_slot:"meta"});return null;});
    assert.deepEqual(await (await request(ok,"meta",{profile:Q})).json(),{owner:A,profile:Q,backup:null});
});
test("invalid envelopes and wrong PIN fail without writing", async () => {
    const never = () => assert.fail("bad envelope reached storage");
    assert.equal((await request(fixture(never),"save",{envelope:one,hash:digest(two)})).status,400);
    assert.equal((await request(fixture(never),"save",{envelope:"{}"})).status,400);
    assert.throws(() => open(one,"000000000000"));
    assert.equal(open(one,PIN),'{"sample":"portable-key"}');
});
test("disposable SQL: two profiles in one account, another account, CAS and rollback", async () => {
    assert.ok(process.env.DANPLUS_PGLITE_ENTRY, "PGlite cache required");
    const {PGlite} = await import(pathToFileURL(process.env.DANPLUS_PGLITE_ENTRY).href);
    const db = new PGlite();
    try {
        await db.exec("create role anon; create role authenticated; create role service_role bypassrls");
        await db.exec(readFileSync(new URL("../lab/online-backup.sql",import.meta.url),"utf8"));
        await db.exec(readFileSync(new URL("../lab/individual-backup.sql",import.meta.url),"utf8"));
        for (const role of ["anon","authenticated"]) {
            await db.exec("set role "+role);
            await assert.rejects(db.query("select * from danplus_individual_backup_lab.revisions"),/permission denied/);
            await assert.rejects(db.query("select public.danplus_individual_backup_read($1,$2,'meta')",[A,P]),/permission denied/);
            await assert.rejects(db.query("select public.danplus_individual_backup_save($1,$2,null,'x','y')",[A,P]),/permission denied/);
            await db.exec("reset role");
        }
        await db.exec("set role service_role");
        const deps = fixture(async (op,args) => {
            const params = op === "save" ? [args.p_owner,args.p_profile,args.p_expected,args.p_envelope,args.p_sha256] : [args.p_owner,args.p_profile,args.p_slot];
            const placeholders = params.map((_,i)=>"$"+(i+1)).join(",");
            return (await db.query("select public.danplus_individual_backup_"+op+"("+placeholders+") as value",params)).rows[0].value;
        });
        const status=async(op,opts)=>(await request(deps,op,opts)).status;
        const read=async(op,opts)=>(await (await request(deps,op,opts)).json()).backup;
        assert.equal(await status("save",{envelope:one}),200);
        const first=await read("meta");
        assert.equal(await read("meta",{profile:Q}),null);
        assert.equal(await status("save",{profile:Q,envelope:two}),200);
        assert.equal(await status("save",{token:"B",profile:R,envelope:three}),200);
        assert.equal(await status("save",{profile:Q,envelope:three,expected:first.revision}),409);
        assert.deepEqual((await Promise.all([two,three].map(envelope=>status("save",{envelope,expected:first.revision})))).sort(),[200,409]);
        assert.equal((await read("previous")).revision,first.revision);
        assert.equal(open((await read("previous")).envelope,PIN),'{"sample":"portable-key"}');
        assert.equal((await read("current",{profile:Q})).envelope,two);
        assert.equal((await read("current",{token:"B",profile:R})).envelope,three);
        await db.exec("reset role");
        await db.exec(readFileSync(new URL("../lab/individual-backup.rollback.sql",import.meta.url),"utf8"));
        assert.equal((await db.query("select to_regnamespace('danplus_individual_backup_lab') as name")).rows[0].name,null);
        assert.equal((await db.query("select to_regnamespace('danplus_backup_lab')::text as name")).rows[0].name,"danplus_backup_lab");
    } finally {await db.close();}
});
