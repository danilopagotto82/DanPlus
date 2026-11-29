import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { test } from "node:test";
import { pathToFileURL } from "node:url";
import { postgresRecoveryIndex } from "../lab/drive-recovery-service.ts";

const runtime = process.env.DANPLUS_LAB_PGLITE;

test("disposable Postgres migration, locked persistence, rollback and private schema", { skip: !runtime }, async () => {
    const { PGlite } = await import(pathToFileURL(runtime));
    const db = new PGlite();
    const localSql = name => readFile(new URL("../lab/" + name, import.meta.url), "utf8");
    try {
        await db.exec(await localSql("drive-recovery-index.sql"));
        await db.exec("create role recovery_lab_untrusted");
        const privileges = await db.query(`
            select has_schema_privilege('recovery_lab_untrusted', 'danplus_recovery_lab', 'usage') as schema_usage,
                   has_table_privilege('recovery_lab_untrusted', 'danplus_recovery_lab.owner_state', 'select') as table_read,
                   relrowsecurity as rls
              from pg_class
             where oid = 'danplus_recovery_lab.owner_state'::regclass
        `);
        assert.deepEqual(privileges.rows, [{ schema_usage: false, table_read: false, rls: true }]);

        const owner = "11111111-1111-4111-8111-111111111111";
        const exclusive = postgresRecoveryIndex(action => db.transaction(action));
        await exclusive(owner, async state => { state.nonces.fixture = 2; });
        await assert.rejects(exclusive(owner, async state => {
            state.nonces.fixture = 3;
            throw new Error("synthetic rollback");
        }), /synthetic rollback/);
        assert.equal(await exclusive(owner, async state => state.nonces.fixture), 2);
        await db.exec(await localSql("drive-recovery-index.rollback.sql"));
        assert.equal((await db.query("select to_regnamespace('danplus_recovery_lab') is null as removed")).rows[0].removed, true);
    } finally {
        await db.close();
    }
});
