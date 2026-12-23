// VN03B: independent HTTPS client. No fetch, storage, analytics or credential relay.
const PROVIDERS = Object.freeze({gemini:"Gemini",groq:"Groq",chatgpt:"OpenAI",claude:"Claude"});
const hex = (bytes) => Array.from(bytes, b => b.toString(16).padStart(2, "0")).join("");
const unhex = (s) => Uint8Array.from(s.match(/../g), n => Number.parseInt(n,16));

export function parseOffer(fragment) {
    const match = /^#dp1[.]([0-9a-f]{32})[.](gemini|groq|chatgpt|claude)[.]([0-9a-f]{64})$/.exec(fragment);
    return match ? {id:match[1], provider:match[2], material:unhex(match[3])} : null;
}
export async function sealReply(offer, rawKey, crypt = globalThis.crypto) {
    const key = rawKey.trim();
    if (!offer || !Object.hasOwn(PROVIDERS,offer.provider) || !/^[0-9a-f]{32}$/.test(offer.id) ||
        offer.material.length !== 32 || !/^[!-~]{1,1024}$/.test(key)) throw new Error("invalid");
    const data = new TextEncoder().encode(JSON.stringify({provider:offer.provider,key}));
    const aad = new TextEncoder().encode("danplus.ask.pairing.v1|" + offer.id + "|" + offer.provider);
    const nonce = crypt.getRandomValues(new Uint8Array(12));
    try {
        const secret = await crypt.subtle.importKey("raw",offer.material,{name:"AES-GCM"},false,["encrypt"]);
        const cipher = new Uint8Array(await crypt.subtle.encrypt({name:"AES-GCM",iv:nonce,additionalData:aad,tagLength:128},secret,data));
        return "dp1." + offer.id + "." + hex(nonce) + "." + hex(cipher);
    } finally { data.fill(0); aad.fill(0); nonce.fill(0); }
}
if (typeof document !== "undefined") {
    const byId = id => document.getElementById(id);
    const status = byId("status"), field = byId("key"), reply = byId("reply");
    let offer = null, sealed = false, expired = false;
    function clear() {
        offer?.material.fill(0); offer = null; field.value = ""; reply.value = "";
        byId("setup").hidden = true; byId("response").hidden = true;
    }
    // Remove the secret-bearing fragment from visible browser history immediately.
    if (location.protocol === "https:" && window.isSecureContext && !location.search &&
        location.pathname === "/ask-pairing" && window.top === window.self) {
        offer = parseOffer(location.hash);
    }
    try { history.replaceState(null, "", location.pathname); } catch { clear(); }
    addEventListener("pagehide", () => { expired = true; clear(); }, {once:true});
    if (offer && globalThis.crypto?.subtle) {
        byId("provider").textContent = "Provedor: " + PROVIDERS[offer.provider];
        status.textContent = "Cadastre a chave do provedor selecionado na TV.";
        byId("setup").hidden = false;
        setTimeout(() => { expired = true; clear(); status.textContent = "Sessão expirada. Escaneie novamente."; },120000);
        byId("seal").addEventListener("click", async () => {
            if (!offer || sealed || expired) return;
            sealed = true; byId("seal").disabled = true;
            const raw = field.value; field.value = "";
            try {
                const result = await sealReply(offer,raw);
                if (expired) return;
                reply.value = result; byId("response").hidden = false;
                byId("setup").hidden = true; status.textContent = "Resposta cifrada. Confirme na TV.";
            } catch {
                if (!expired) status.textContent = "Não foi possível cifrar. Escaneie um novo QR.";
                clear();
            } finally { offer?.material.fill(0); offer = null; }
        });
        byId("copy").addEventListener("click", async () => {
            if (!reply.value || expired) return;
            try { await navigator.clipboard.writeText(reply.value); status.textContent = "Resposta copiada. Cole na TV."; }
            catch { reply.select(); status.textContent = "Selecione e copie a resposta manualmente."; }
        });
    } else { clear(); status.textContent = "Sessão inválida. Use o QR da TV em uma página HTTPS confiável."; }
}
