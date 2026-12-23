import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { test } from "node:test";
import { handle } from "../lab/online-backup/supabase/functions/danplus-device-backup/index.ts";
const LAB = "https://thqbxidirbqvbtbfaudc.supabase.co", NUVIO = "https://api.nuvio.tv";
const A = "a0000000-0000-0000-0000-000000000001", B = "b0000000-0000-0000-0000-000000000002";
const D1 = "d0000000-0000-0000-0000-000000000001", D2 = "d0000000-0000-0000-0000-000000000002";
const envelope = JSON.stringify({format:"danplus-online-backup", version:1, kdf:"PBKDF2WithHmacSHA256", iterations:600000,
 salt:Buffer.alloc(16).toString("base64"), iv:Buffer.alloc(12).toString("base64"), data:Buffer.alloc(32).toString("base64")});
const sha = createHash("sha256").update(envelope).digest("hex");
const deps = (storage) => ({labUrl:LAB, labKey:"fixture-service", nuvioKey:"fixture-publishable", fetch:async (url, options) => {
 const owner = options.headers.Authorization === "Bearer B" ? B : A;
 if (url === NUVIO+"/auth/v1/user") {
   if (options.headers.Authorization === "Bearer invalid") return new Response(null,{status:401});
   return Response.json({id:owner,is_anonymous:false});
 }
 if (url === NUVIO+"/rest/v1/rpc/get_sync_owner") return Response.json(owner);
 assert.ok(url.startsWith(LAB+"/rest/v1/rpc/danplus_device_backup_"));
 return Response.json(await storage(url.split("_").at(-1),JSON.parse(options.body)));
}});
function request(d, op, {device=D1, token="A", expected="none", name="Shield Sala", invalidHash=false}={}) {
 const headers = {Authorization:"Bearer "+token};
 if(op==="save") Object.assign(headers,{"If-Match":expected,"X-Backup-SHA256":invalidHash?"0".repeat(64):sha,
  "X-Device-Name":encodeURIComponent(name),"X-Device-Manufacturer":"NVIDIA","X-Device-Model":"Shield","X-Device-Sdk":"32"});
 return handle(new Request(LAB+"/functions/v1/danplus-device-backup?op="+op+(op==="list"?"":"&installation="+device),
 {method:op==="save"?"POST":"GET", headers, body:op==="save"?envelope:undefined}),d);
}
test("invalid owner, device ID or digest never reaches storage", async()=>{
 const d=deps(()=>assert.fail("storage not allowed"));
 assert.equal((await request(d,"list",{token:"invalid"})).status,401);
 assert.equal((await request(d,"meta",{device:"bad"})).status,400);
 assert.equal((await request(d,"save",{invalidHash:true})).status,400);
 assert.equal((await request(d,"save",{name:"\n"})).status,400);
});
test("device namespaces and owner separation, previous revision and CAS",async()=>{
 const rows=new Map();
 let n=0;
 const d=deps((op,args)=>{
  if(op==="list") return [...rows.values()].filter(r=>r.owner===args.p_owner).map(({owner,envelope,...rest})=>rest);
  const key=args.p_owner+"/"+args.p_device, old=rows.get(key);
  if(op==="read") return old && (args.p_slot!=="previous"?old:old.previous)||null;
  assert.equal(op,"save");
  if((old?.revision??null)!==args.p_expected) return null;
  const row={owner:args.p_owner,installation:args.p_device,revision:"r"+(++n),savedAt:"2026-12-01T12:00:00Z",
    sha256:args.p_sha256,envelope:args.p_envelope,name:args.p_name,manufacturer:args.p_manufacturer,model:args.p_model,sdk:args.p_sdk,
    previous:old??null,previousRevision:old?.revision??null,previousSavedAt:old?.savedAt??null};
  // CAS values must be UUID strings at the public boundary.
  row.revision = "e0000000-0000-0000-0000-"+String(n).padStart(12,"0");
  rows.set(key,row); return row;
 });
 const first=(await (await request(d,"save")).json()).backup;
 assert.equal((await request(d,"save",{device:D2,name:"Shield Quarto"})).status,200);
 assert.equal((await request(d,"save")).status,409);
 assert.equal((await request(d,"save",{expected:first.revision})).status,200);
 assert.equal((await request(d,"previous")).status,200);
 assert.equal((await request(d,"current",{token:"B"})).status,404);
 const list=await (await request(d,"list")).json(); assert.equal(list.devices.length,2);
 const other=await (await request(d,"list",{token:"B"})).json(); assert.equal(other.devices.length,0);
});
