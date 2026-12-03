/**
 * GDriveStream Stateless Google OAuth Token Broker (Cloudflare Worker)
 *
 * Holds WEB_CLIENT_ID and WEB_CLIENT_SECRET safely as encrypted Cloudflare Secrets
 * so the Android APK and Kindle plugin NEVER embed a confidential client_secret.
 *
 * Stores ZERO user data, emails, tokens, or Google Drive metadata.
 *
 * Deploy:
 *   cd tools/cloudflare-oauth-worker
 *   npx wrangler login
 *   npx wrangler secret put WEB_CLIENT_ID
 *   npx wrangler secret put WEB_CLIENT_SECRET
 *   npx wrangler deploy
 */

const TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token";

const CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type",
};

function jsonResponse(obj, status = 200) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store",
      ...CORS_HEADERS,
    },
  });
}

export default {
  async fetch(request, env) {
    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: CORS_HEADERS });
    }

    if (request.method === "GET") {
      return jsonResponse({
        ok: true,
        service: "gdrivestream-oauth-broker",
        configured: Boolean(env.WEB_CLIENT_ID && env.WEB_CLIENT_SECRET),
      });
    }

    if (request.method !== "POST") {
      return jsonResponse({ error: "Method not allowed" }, 405);
    }

    if (!env.WEB_CLIENT_ID || !env.WEB_CLIENT_SECRET) {
      return jsonResponse({ error: "Broker secrets not configured" }, 500);
    }

    let body;
    try {
      body = await request.json();
    } catch {
      return jsonResponse({ error: "Invalid JSON body" }, 400);
    }

    const action = String(body.action || "").trim();
    const form = new URLSearchParams();
    form.set("client_id", env.WEB_CLIENT_ID);
    form.set("client_secret", env.WEB_CLIENT_SECRET);

    if (action === "exchange") {
      const code = String(body.code || "").trim();
      if (!code) {
        return jsonResponse({ error: "Missing authorization code" }, 400);
      }
      form.set("grant_type", "authorization_code");
      form.set("code", code);
      if (body.redirect_uri) {
        form.set("redirect_uri", String(body.redirect_uri));
      }
      if (body.code_verifier) {
        form.set("code_verifier", String(body.code_verifier));
      }
    } else if (action === "refresh") {
      const refreshToken = String(body.refresh_token || "").trim();
      if (!refreshToken) {
        return jsonResponse({ error: "Missing refresh_token" }, 400);
      }
      form.set("grant_type", "refresh_token");
      form.set("refresh_token", refreshToken);
    } else {
      return jsonResponse({ error: "Unsupported action; expected 'exchange' or 'refresh'" }, 400);
    }

    const googleRes = await fetch(TOKEN_ENDPOINT, {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: form.toString(),
    });
    const text = await googleRes.text();

    let parsed;
    try {
      parsed = JSON.parse(text);
    } catch {
      return jsonResponse({ error: "Unexpected response from Google OAuth" }, 502);
    }

    if (!googleRes.ok) {
      return jsonResponse(
        {
          error: parsed.error || "oauth_error",
          error_description: parsed.error_description || "Token request rejected by Google",
        },
        googleRes.status
      );
    }

    // Forward only standard OAuth token fields + public client_id (never client_secret).
    const out = {
      access_token: parsed.access_token || "",
      expires_in: parsed.expires_in || 3600,
      token_type: parsed.token_type || "Bearer",
      scope: parsed.scope || "",
      client_id: env.WEB_CLIENT_ID,
    };
    if (parsed.refresh_token) {
      out.refresh_token = parsed.refresh_token;
    }
    return jsonResponse(out, 200);
  },
};
