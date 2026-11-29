// Detached LAB policy. The deployed OAuth broker does not import this module.
export const PURPOSE = "danplus-owner-recovery-v1";
export const DRIVE_FILE = "https://www.googleapis.com/auth/drive.file";

export type Role = "PUBLISHER" | "RECEIVER";
type Operation = "discover" | "read" | "create" | "confirm";
export type Identity = {
    actor: string;
    owner: string;
    device: string;
    googleAccount: string;
    oauthClient: string;
    oauthScope: string;
};
export type Consent = {
    purpose: string;
    identity: Identity;
    profiles: readonly string[];
    role: Role;
    publisherDevice: string;
    expiresAtMs: number;
};
type Dependencies = {
    // Backed by the owner's explicit confirmation, including designation of the publisher.
    // The resolver returns nothing for a revoked, replaced or unconfirmed role.
    confirmed: (receipt: string) => Promise<Consent | undefined>;
    // Verified session/owner, device proof and Google's permissionId from the current OAuth grant.
    identity: () => Promise<Identity | undefined>;
    ownedProfiles: (owner: string) => Promise<ReadonlySet<string>>;
    now: () => number;
};

export async function authorizeDriveRecovery(receipt: string, operation: Operation, deps: Dependencies): Promise<Consent | undefined> {
    if (!/^[A-Za-z0-9_-]{43}$/.test(receipt) || !["discover", "read", "create", "confirm"].includes(operation)) return;
    const grant = await deps.confirmed(receipt);
    const identity = await deps.identity();
    if (!grant || !identity || grant.purpose !== PURPOSE || identity.actor !== identity.owner ||
        identity.oauthScope !== DRIVE_FILE || !Number.isSafeInteger(grant.expiresAtMs) || grant.expiresAtMs <= deps.now() ||
        (grant.role !== "PUBLISHER" && grant.role !== "RECEIVER") ||
        typeof grant.publisherDevice !== "string" || !grant.publisherDevice.trim() || grant.publisherDevice.length > 1024 ||
        ((grant.role === "PUBLISHER") !== (grant.publisherDevice === identity.device)) ||
        ((operation === "create" || operation === "confirm") && grant.role !== "PUBLISHER")) return;

    const fields: (keyof Identity)[] = ["actor", "owner", "device", "googleAccount", "oauthClient", "oauthScope"];
    if (fields.some(field => typeof identity[field] !== "string" || !identity[field].trim() ||
        identity[field].length > 1024 || identity[field] !== grant.identity[field])) return;

    const profiles = [...grant.profiles];
    if (!profiles.length || profiles.length > 32 || new Set(profiles).size !== profiles.length) return;
    const owned = await deps.ownedProfiles(identity.owner);
    if (profiles.some(id => typeof id !== "string" || !id.trim() || id.length > 256 || !owned.has(id))) return;
    if (grant.expiresAtMs <= deps.now()) return;
    return { ...grant, identity: { ...identity }, profiles: profiles.sort() };
}
