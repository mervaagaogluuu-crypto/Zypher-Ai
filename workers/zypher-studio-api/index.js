const CORS_HEADERS = {
  "access-control-allow-origin": "https://mervaagaogluuu-crypto.github.io",
  "access-control-allow-methods": "GET, POST, OPTIONS",
  "access-control-allow-headers": "content-type",
  "cache-control": "no-store"
};

function json(data, status = 200) {
  return new Response(JSON.stringify(data), {
    status,
    headers: { ...CORS_HEADERS, "content-type": "application/json; charset=utf-8" }
  });
}

export default {
  async fetch(request) {
    const url = new URL(request.url);
    if (request.method === "OPTIONS") return new Response(null, { headers: CORS_HEADERS });

    if (url.pathname === "/health" && request.method === "GET") {
      return json({
        ok: true,
        service: "Zypher Studio API",
        videoGeneration: "disabled",
        policy: "Zypher-owned-model-only",
        message: "No external video provider is connected. Generation remains disabled until Zypher's own model is validated."
      });
    }

    if ((url.pathname === "/api/generate" && request.method === "POST") ||
        (url.pathname === "/api/video" && request.method === "GET")) {
      return json({
        error: "Videogenerierung ist gesperrt. Zypher verwendet keine externen Videogeneratoren. Die Funktion wird erst mit einem vollständig integrierten und validierten eigenen Zypher-Modell aktiviert."
      }, 410);
    }

    return json({ error: "Not found", endpoints: ["/health"] }, 404);
  }
};
