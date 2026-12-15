// Supabase Edge Function "push": envía notificaciones por Firebase Cloud Messaging (FCM v1).
// Secretos necesarios: FCM_SERVICE_ACCOUNT (JSON completo), PUSH_SECRET.
// SUPABASE_URL y SUPABASE_SERVICE_ROLE_KEY ya existen por defecto.
import { createClient } from "https://esm.sh/@supabase/supabase-js@2.45.4";

const sb = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!);
const SECRET = Deno.env.get("PUSH_SECRET") ?? "";
const SA = JSON.parse(Deno.env.get("FCM_SERVICE_ACCOUNT") ?? "{}");
const enc = new TextEncoder();
const cors = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type, x-push-secret",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};
const json = (o: unknown, status = 200) =>
  new Response(JSON.stringify(o), { status, headers: { ...cors, "Content-Type": "application/json" } });

function b64url(data: Uint8Array | string): string {
  const bytes = typeof data === "string" ? enc.encode(data) : data;
  let s = "";
  for (const b of bytes) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

let cached: { t: string; exp: number } | null = null;
async function accessToken(): Promise<string> {
  if (cached && cached.exp > Date.now() + 60_000) return cached.t;
  const now = Math.floor(Date.now() / 1000);
  const head = b64url(JSON.stringify({ alg: "RS256", typ: "JWT" }));
  const claim = b64url(JSON.stringify({
    iss: SA.client_email,
    scope: "https://www.googleapis.com/auth/firebase.messaging",
    aud: "https://oauth2.googleapis.com/token",
    iat: now,
    exp: now + 3600,
  }));
  const pem = String(SA.private_key).replace(/-----[^-]+-----/g, "").replace(/\s+/g, "");
  const der = Uint8Array.from(atob(pem), (c) => c.charCodeAt(0));
  const key = await crypto.subtle.importKey(
    "pkcs8", der, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"],
  );
  const sig = new Uint8Array(await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, enc.encode(`${head}.${claim}`)));
  const r = await fetch("https://oauth2.googleapis.com/token", {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({
      grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
      assertion: `${head}.${claim}.${b64url(sig)}`,
    }),
  });
  const j = await r.json();
  if (!j.access_token) throw new Error("oauth: " + JSON.stringify(j));
  cached = { t: j.access_token, exp: Date.now() + (j.expires_in ?? 3600) * 1000 };
  return cached.t;
}

async function sendFcm(token: string, data: Record<string, string>, ttl: string) {
  const at = await accessToken();
  const r = await fetch(`https://fcm.googleapis.com/v1/projects/${SA.project_id}/messages:send`, {
    method: "POST",
    headers: { Authorization: `Bearer ${at}`, "Content-Type": "application/json" },
    body: JSON.stringify({ message: { token, data, android: { priority: "HIGH", ttl } } }),
  });
  if (!r.ok) {
    const t = await r.text();
    console.error("fcm", r.status, t);
    if (r.status === 404 || t.includes("UNREGISTERED")) await sb.from("push_tokens").delete().eq("token", token);
  }
}

function plain(b: unknown): string {
  const s = String(b ?? "");
  const m = /^\[\[foto:([^\]\s]+)\]\]\s*([\s\S]*)$/.exec(s);
  return (m ? "📷 Foto" + (m[2] ? ": " + m[2] : "") : s).slice(0, 140);
}

Deno.serve(async (req) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: cors });
  try {
    const body = await req.json();
    let sender = "", home = "", kind = "", text = "", callId = "";

    if (SECRET && req.headers.get("x-push-secret") === SECRET && body.type === "row") {
      // Disparado por la base de datos (trigger)
      const r = body.record ?? {};
      home = String(r.home_id ?? "");
      if (body.table === "messages") { kind = "chat"; sender = r.author; text = plain(r.body); }
      else if (body.table === "notes") { kind = "note"; sender = r.author; text = String(r.text ?? "").slice(0, 140); }
      else if (body.table === "photos") { kind = "photo"; sender = r.author; }
      else if (body.table === "answers") { kind = "answer"; sender = r.user_id; }
      else return json({ ok: false, error: "tabla no soportada" }, 400);
    } else {
      // Llamado desde la app (usuario con sesión)
      const jwt = (req.headers.get("Authorization") ?? "").replace(/^Bearer\s+/i, "");
      const { data: u } = await sb.auth.getUser(jwt);
      if (!u?.user) return json({ ok: false, error: "no autorizado" }, 401);
      if (body.type !== "call") return json({ ok: false, error: "tipo no soportado" }, 400);
      kind = "call"; sender = u.user.id; home = String(body.home_id ?? ""); callId = String(body.id ?? "");
    }

    if (!home || !sender) return json({ ok: false, error: "faltan datos" }, 400);
    const { data: mem } = await sb.from("members").select("user_id,name").eq("home_id", home);
    if (!mem?.some((m) => m.user_id === sender)) return json({ ok: false, error: "no es miembro" }, 403);
    const name = mem.find((m) => m.user_id === sender)?.name ?? "Tu pareja";
    const rcpt = mem.filter((m) => m.user_id !== sender).map((m) => m.user_id);
    if (!rcpt.length) return json({ ok: true, sent: 0 });
    const { data: toks } = await sb.from("push_tokens").select("token").in("user_id", rcpt);
    if (!toks?.length) return json({ ok: true, sent: 0 });

    let data: Record<string, string>, ttl = "86400s";
    if (kind === "chat") data = { type: "chat", title: `💬 ${name}`, body: text, open: "chat" };
    else if (kind === "note") data = { type: "note", title: `🧲 ${name} dejó una nota en la nevera`, body: text, open: "" };
    else if (kind === "photo") data = { type: "photo", title: `📷 ${name}`, body: "subió una foto", open: "" };
    else if (kind === "answer") data = { type: "answer", title: `🍳 ${name}`, body: "respondió la pregunta del día", open: "q" };
    else {
      data = { type: "call", title: `📞 ${name} te está llamando`, body: "Toca para contestar", open: "call", call_id: callId, ts: String(Date.now()) };
      ttl = "45s";
    }
    await Promise.all(toks.map((t) => sendFcm(t.token, data, ttl)));
    return json({ ok: true, sent: toks.length });
  } catch (e) {
    console.error(e);
    return json({ ok: false, error: String(e) }, 500);
  }
});
