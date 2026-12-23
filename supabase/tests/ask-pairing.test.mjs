import test from "node:test";
import assert from "node:assert/strict";
import { webcrypto, createDecipheriv } from "node:crypto";
import { parseOffer, sealReply } from "../portal/ask-pairing.mjs";
const sid = "01".repeat(16), secret = "23".repeat(32);
const offer = () => parseOffer("#dp1." + sid + ".groq." + secret);
test("reject malformed offers, custom providers and noncanonical material", () => {
    for (const value of ["", "#dp1."+sid+".other."+secret, "#dp1."+sid+".groq."+secret+"00", "#dp1."+sid+".groq."+secret.toUpperCase()+"!"]) assert.equal(parseOffer(value),null);
});
test("WebCrypto reply interoperates with AES-256-GCM and exact Kotlin AAD", async () => {
    const sealed = await sealReply(offer(),"fixture-key",webcrypto);
    const [v,id,iv,body] = sealed.split(".");
    assert.equal(v,"dp1"); assert.equal(id,sid); assert.equal(iv.length,24);
    const b = Buffer.from(body,"hex"), decipher = createDecipheriv("aes-256-gcm",Buffer.from(secret,"hex"),Buffer.from(iv,"hex"));
    decipher.setAAD(Buffer.from("danplus.ask.pairing.v1|"+sid+"|groq"));
    decipher.setAuthTag(b.subarray(-16));
    assert.deepEqual(JSON.parse(Buffer.concat([decipher.update(b.subarray(0,-16)),decipher.final()]).toString()),{provider:"groq",key:"fixture-key"});
});
test("reject whitespace-only, control chars, oversized and non-ASCII keys", async () => {
    for(const k of [" ", "abc def", "a\nb", "x".repeat(1025), "chavé"]) await assert.rejects(sealReply(offer(),k,webcrypto));
});
test("random IVs differ and max supported input fits TV reply limit", async () => {
    const first = await sealReply(offer(),'"'.repeat(1024),webcrypto), second = await sealReply(offer(),'"'.repeat(1024),webcrypto);
    assert.notEqual(first.split(".")[2],second.split(".")[2]); assert.ok(first.length <= 4608);
});
