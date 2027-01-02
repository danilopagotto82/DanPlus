(function(global) {
"use strict";
function parse(fragment) {
  const m=/^#dp2[.]([0-9a-f]{32})[.](gemini|groq|chatgpt|claude|seekr)[.]([0-9a-f]{64})[.]([0-9a-f]{64})$/.exec(fragment);
  return m ? {id:m[1],provider:m[2],material:m[3],write:m[4]} : null;
}
function parsePrompt(fragment) {
  const m=/^#dp2prompt[.]([0-9a-f]{32})[.]([0-9a-f]{64})$/.exec(fragment);
  return m ? {id:m[1],write:m[2]} : null;
}
function validKey(provider, raw) {
  return typeof raw==="string" && /^[!-~]{1,1024}$/.test(raw) && (provider!=="seekr" || /^sk_live_[0-9a-fA-F]{64}$/.test(raw));
}
function encrypt(offer, raw, crypto, library) {
  if (!offer || !validKey(offer.provider, raw)) throw Error("invalid");
  const nonce=new Uint8Array(12);
  crypto.getRandomValues(nonce);
  const nonceHex=Array.from(nonce,x=>x.toString(16).padStart(2,"0")).join("");
  const hex=library.codec.hex, utf8=library.codec.utf8String;
  const key=hex.toBits(offer.material);
  const plain=utf8.toBits(JSON.stringify({provider:offer.provider,key:raw}));
  try {
    const aad=utf8.toBits("danplus.ask.pairing.v1|"+offer.id+"|"+offer.provider);
    const enc=library.mode.gcm.encrypt(new library.cipher.aes(key),plain,hex.toBits(nonceHex),aad,128);
    return {id:offer.id,write:offer.write,reply:"dp1."+offer.id+"."+nonceHex+"."+hex.fromBits(enc)};
  } finally { key.fill(0);plain.fill(0);nonce.fill(0);offer.material="";offer.write=""; }
}
function mount(win,doc) {
  const form=doc.querySelector("form"), input=doc.querySelector("input"), button=doc.querySelector("button"), status=doc.querySelector("[role=status]");
  const okOrigin = win.top===win.self && win.location.protocol==="http:" && win.location.pathname==="/" && !win.location.search;
  const rawHash = okOrigin ? win.location.hash : "";
  let offer = parse(rawHash);
  let promptOffer = offer ? null : parsePrompt(rawHash);
  function clear(){if(offer){offer.material="";offer.write="";}if(promptOffer){promptOffer.write="";}offer=null;promptOffer=null;input.value="";button.disabled=true;}
  try{win.history.replaceState(null,"","/");}catch{clear();}
  if(promptOffer){
    const h2=doc.querySelector("h2"), label=doc.querySelector("label");
    if(h2) h2.textContent="Digite no celular";
    if(label) label.textContent="Pergunte ao DanPlus";
    input.type="text";
    input.maxLength=280;
    input.placeholder="Ex: filmes de fic\u00e7\u00e3o cient\u00edfica com reviravolta";
    button.textContent="Enviar pergunta para a TV";
    button.disabled=false;
    status.textContent="Digite sua pergunta e envie para a TV.";
    const expiry=win.setTimeout(()=>{clear();status.textContent="QR expirado. Gere outro na TV.";},120000);
    win.addEventListener("pagehide",clear,{once:true});
    form.addEventListener("submit",async event=>{
      event.preventDefault();if(!promptOffer||button.disabled)return;
      const text=input.value.trim();if(!text){status.textContent="Digite uma pergunta.";return;}
      button.disabled=true;
      try {
        const response=await win.fetch("/api/prompt",{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify({id:promptOffer.id,write:promptOffer.write,prompt:text}),credentials:"omit",cache:"no-store",redirect:"error",referrerPolicy:"no-referrer"});
        if(response.ok){input.value="";status.textContent="Pergunta enviada para a TV!";}
        else{status.textContent="Falha no envio. Escaneie o QR na TV novamente.";}
      } catch {status.textContent="Falha no envio. Verifique o Wi-Fi.";}
      finally {if(promptOffer) button.disabled=false;}
    });
    return;
  }
  if(!offer || !win.crypto || !win.sjcl){clear();status.textContent="Escaneie um novo QR na TV.";return;}
  const label=doc.querySelector("label");
  if (offer.provider==="seekr" && label) label.textContent="Chave de API do Seekr.tv";
  button.disabled=false;status.textContent="Digite a chave e confirme na TV.";
  const expiry=win.setTimeout(()=>{clear();status.textContent="QR expirado. Gere outro na TV.";},120000);
  win.addEventListener("pagehide",clear,{once:true});
  form.addEventListener("submit",async event=>{
    event.preventDefault();if(!offer||button.disabled)return;
    const raw=input.value.trim();if(!validKey(offer.provider,raw)){status.textContent="Informe uma chave v\u00e1lida.";return;}
    button.disabled=true;input.value="";
    try {
      const payload=encrypt(offer,raw,win.crypto,win.sjcl);
      const response=await win.fetch("/api/submit",{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify(payload),credentials:"omit",cache:"no-store",redirect:"error",referrerPolicy:"no-referrer"});
      status.textContent=response.ok?"Enviado. Confirme na TV.":"Falha no envio. Gere outro QR na TV.";
    } catch {status.textContent="Falha no envio. Gere outro QR na TV.";}
    finally {win.clearTimeout(expiry);clear();}
  });
}
if(typeof module!=="undefined" && module.exports)module.exports={parse,encrypt,validKey};
else mount(global,global.document);
})(typeof window!=="undefined"?window:globalThis);
