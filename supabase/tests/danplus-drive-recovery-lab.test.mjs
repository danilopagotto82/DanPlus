import assert from "node:assert/strict";
import { test } from "node:test";
import { handleDriveAuthorization } from "../functions/danplus-drive-auth/index.ts";
import { authorizeDriveRecovery } from "../lab/drive-recovery-authorization.ts";

const owner = "11111111-1111-4111-8111-111111111111";
const delegate = "22222222-2222-4222-8222-222222222222";
const scope = "https://www.googleapis.com/auth/drive.file";
const receipt = "A".repeat(43);

async function oauth(actor) {
    const oauthClient = "fixture-oauth-client";
    const deps = {
        config: { clientId: oauthClient, clientSecret: "fixture", ticketSecret: "fixture".repeat(5), owners: [owner] },
        now: () => 100,
        admit: async () => true,
        fetch: async (url, request) => {
            if (url.endsWith("/auth/v1/user")) return Response.json({ id: actor, is_anonymous: false });
            if (url.endsWith("/get_sync_owner")) return Response.json(owner);
            if (url.endsWith("/device/code")) {
                assert.equal(request.body.get("scope"), scope);
                return Response.json({ device_code: "fixture-device", user_code: "fixture-code",
                    verification_url: "https://www.google.com/device", interval: 5, expires_in: 60 });
            }
            if (url.endsWith("/token")) return Response.json({ access_token: "fixture-access", refresh_token: "fixture-refresh",
                token_type: "Bearer", expires_in: 60, scope });
            throw new Error("Unexpected upstream");
        },
    };
    const call = async body => {
        const response = await handleDriveAuthorization(new Request("https://fixture.test", {
            method: "POST", body: JSON.stringify(body),
            headers: { Authorization: "Bearer fixture.jwt.token", "X-Nuvio-Publishable-Key": "fixture-publishable-key" },
        }), deps);
        assert.equal(response.status, 200);
        return response.json();
    };
    const start = await call({ operation: "start" });
    const grant = await call({ operation: "poll", device_code: start.device_code });
    return { grant, identity: { actor, owner, oauthClient: grant.client_id, oauthScope: grant.scope,
        googleAccount: "fixture-google-permission-id", device: "fixture-device-id" } };
}

test("legacy OAuth works for a delegate, while recovery requires an owner and its own confirmed receipt", async () => {
    const { grant, identity } = await oauth(delegate);
    const deps = { confirmed: async () => undefined, identity: async () => identity,
        ownedProfiles: async () => new Set(["profile-a"]), now: () => 100 };
    assert.equal(await authorizeDriveRecovery(grant.refresh_proof, "read", deps), undefined);
    deps.confirmed = async () => ({ purpose: "danplus-owner-recovery-v1", identity, profiles: ["profile-a"],
        role: "RECEIVER", publisherDevice: "fixture-publisher", expiresAtMs: 101 });
    assert.equal(await authorizeDriveRecovery(receipt, "read", deps), undefined);
});

test("authority binds consent to role, device, Google identity, owned profile set, purpose and lifetime", async () => {
    const { identity } = await oauth(owner);
    const approved = { purpose: "danplus-owner-recovery-v1", identity, profiles: ["profile-b", "profile-a"],
        role: "RECEIVER", publisherDevice: "fixture-publisher", expiresAtMs: 101 };
    const verified = { confirmed: async key => key === receipt ? approved : undefined, identity: async () => identity,
        ownedProfiles: async () => new Set(["profile-a", "profile-b"]), now: () => 100 };
    for (const operation of ["discover", "read"]) {
        assert.deepEqual((await authorizeDriveRecovery(receipt, operation, verified)).profiles, ["profile-a", "profile-b"]);
    }
    assert.equal(await authorizeDriveRecovery(receipt, "create", verified), undefined);
    assert.equal(await authorizeDriveRecovery(receipt, "confirm", verified), undefined);
    assert.equal(await authorizeDriveRecovery("B".repeat(43), "read", verified), undefined);
    for (const change of [{ googleAccount: "wrong" }, { device: "other" }, { oauthClient: "other" }, { oauthScope: "broader" }]) {
        assert.equal(await authorizeDriveRecovery(receipt, "read", { ...verified, identity: async () => ({ ...identity, ...change }) }), undefined);
    }
    assert.equal(await authorizeDriveRecovery(receipt, "read", { ...verified, now: () => 101 }), undefined);
    assert.equal(await authorizeDriveRecovery(receipt, "read", { ...verified, ownedProfiles: async () => new Set(["profile-a"]) }), undefined);
    assert.equal(await authorizeDriveRecovery(receipt, "read", { ...verified,
        confirmed: async () => ({ ...approved, purpose: "renew" }) }), undefined);
    assert.equal(await authorizeDriveRecovery(receipt, "create", { ...verified,
        confirmed: async () => ({ ...approved, role: "PUBLISHER" }) }), undefined);
    assert.ok(await authorizeDriveRecovery(receipt, "create", { ...verified,
        confirmed: async () => ({ ...approved, role: "PUBLISHER", publisherDevice: identity.device }) }));
    assert.ok(await authorizeDriveRecovery(receipt, "confirm", { ...verified,
        confirmed: async () => ({ ...approved, role: "PUBLISHER", publisherDevice: identity.device }) }));
});
