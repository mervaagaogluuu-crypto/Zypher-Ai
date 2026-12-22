const SPACE = "https://lightricks-ltx-video-distilled.hf.space";

function json(data, status = 200) {
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      "content-type": "application/json; charset=utf-8",
      "access-control-allow-origin": "https://mervaagaogluuu-crypto.github.io",
      "access-control-allow-methods": "GET, POST, OPTIONS",
      "access-control-allow-headers": "content-type",
      "cache-control": "no-store"
    }
  });
}

function extractVideoPath(value, depth = 0) {
  if (depth > 8 || value == null) return null;
  if (typeof value === "string") {
    const candidate = value.trim();
    if (candidate.startsWith("/tmp/") && !candidate.includes("..")) return candidate;
    if (candidate.startsWith("/gradio_api/file=") || candidate.startsWith("/file=")) {
      try {
        const marker = candidate.startsWith("/gradio_api/file=") ? "/gradio_api/file=" : "/file=";
        const decoded = decodeURIComponent(candidate.slice(marker.length).split("?")[0]);
        if (decoded.startsWith("/tmp/") && !decoded.includes("..")) return decoded;
      } catch {}
    }
    if (/^https?:\/\//i.test(candidate)) {
      try {
        const parsed = new URL(candidate);
        if (parsed.hostname !== new URL(SPACE).hostname) return null;
        for (const marker of ["/gradio_api/file=", "/file="]) {
          const index = parsed.pathname.indexOf(marker);
          if (index >= 0) {
            const decoded = decodeURIComponent(parsed.pathname.slice(index + marker.length));
            if (decoded.startsWith("/tmp/") && !decoded.includes("..")) return decoded;
          }
        }
      } catch {}
    }
    return null;
  }
  if (Array.isArray(value)) {
    for (const item of value) {
      const found = extractVideoPath(item, depth + 1);
      if (found) return found;
    }
    return null;
  }
  if (typeof value === "object") {
    for (const key of ["video", "file", "path", "url", "name"]) {
      if (key in value) {
        const found = extractVideoPath(value[key], depth + 1);
        if (found) return found;
      }
    }
    for (const [key, nested] of Object.entries(value)) {
      if (!["video", "file", "path", "url", "name"].includes(key)) {
        const found = extractVideoPath(nested, depth + 1);
        if (found) return found;
      }
    }
  }
  return null;
}

function corsHeaders() {
  return {
    "access-control-allow-origin": "https://mervaagaogluuu-crypto.github.io",
    "access-control-allow-methods": "GET, POST, OPTIONS",
    "access-control-allow-headers": "content-type"
  };
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (request.method === "OPTIONS") return new Response(null, { headers: corsHeaders() });

    if (url.pathname === "/health" && request.method === "GET") {
      return json({ ok: true, service: "Zypher Studio API", provider: "Hugging Face Space", model: "Lightricks/ltx-video-distilled" });
    }

    if (url.pathname === "/api/video" && request.method === "GET") {
      if (!env.HF_TOKEN) return json({ error: "Video provider is not configured." }, 503);
      const path = url.searchParams.get("path") || "";
      if (!path.startsWith("/tmp/") || path.includes("..") || path.length > 1000) {
        return json({ error: "Invalid video file reference." }, 400);
      }
      try {
        const response = await fetch(`${SPACE}/gradio_api/file=${encodeURIComponent(path)}`, {
          headers: { "X-HF-Authorization": `Bearer ${env.HF_TOKEN}` }
        });
        if (!response.ok) return json({ error: `Video download failed (HTTP ${response.status}).` }, 502);
        const headers = new Headers(corsHeaders());
        headers.set("content-type", response.headers.get("content-type") || "video/mp4");
        headers.set("content-disposition", 'inline; filename="zypher-studio-video.mp4"');
        headers.set("cache-control", "private, no-store");
        return new Response(response.body, { status: 200, headers });
      } catch (error) {
        return json({ error: error instanceof Error ? error.message : "Video download failed." }, 502);
      }
    }

    if (url.pathname === "/api/generate" && request.method === "POST") {
      if (!env.HF_TOKEN) return json({ error: "HF_TOKEN is not configured on the Worker." }, 503);
      let body;
      try { body = await request.json(); } catch { return json({ error: "Expected a JSON request body." }, 400); }
      const requestedModel = typeof body.model === "string" ? body.model : "ltx-video-distilled";
      if (requestedModel !== "ltx-video-distilled") return json({ error: "Dieses Modell ist im Zypher-Backend nicht freigeschaltet. Bitte nutze den externen Anbieter oder warte auf einen eigenen GPU-Worker." }, 400);
      const prompt = typeof body.prompt === "string" ? body.prompt.trim() : "";
      if (!prompt) return json({ error: "A non-empty prompt is required." }, 400);
      if (prompt.length > 700) return json({ error: "Der Prompt ist zu lang für das aktuelle LTX-Testprofil. Bitte auf maximal 700 Zeichen kürzen." }, 400);

      const duration = Math.min(8.5, Math.max(0.3, Number(body.duration) || 5));
      const headers = { "X-HF-Authorization": `Bearer ${env.HF_TOKEN}` };
      try {
        const configResponse = await fetch(`${SPACE}/config`, { headers });
        if (!configResponse.ok) return json({ error: `Hugging Face Space config returned HTTP ${configResponse.status}.` }, 502);
        const config = await configResponse.json();
        const dependency = (config.dependencies || []).find(item => item.api_name === "text_to_video");
        if (!dependency) return json({ error: "The Space text_to_video endpoint was not found." }, 502);

        const sessionHash = crypto.randomUUID().replaceAll("-", "").slice(0, 16);
        const joinResponse = await fetch(`${SPACE}/gradio_api/queue/join`, {
          method: "POST",
          headers: { ...headers, "content-type": "application/json" },
          body: JSON.stringify({
            data: [
              prompt,
              body.negative_prompt || "worst quality, inconsistent motion, blurry, jittery, distorted",
              null, null, 512, 704, "text-to-video",
              duration, 9, 42, true, 1, false
            ],
            fn_index: dependency.id,
            session_hash: sessionHash
          })
        });
        if (!joinResponse.ok) return json({ error: `Hugging Face queue returned HTTP ${joinResponse.status}.` }, 502);

        const streamResponse = await fetch(`${SPACE}/gradio_api/queue/data?session_hash=${sessionHash}`, { headers });
        if (!streamResponse.ok || !streamResponse.body) return json({ error: `Hugging Face result stream returned HTTP ${streamResponse.status}.` }, 502);

        const sseHeaders = new Headers(corsHeaders());
        sseHeaders.set("content-type", "text/event-stream; charset=utf-8");
        sseHeaders.set("cache-control", "no-cache, no-transform");
        sseHeaders.set("x-accel-buffering", "no");
        const responseBody = new ReadableStream({
          start(controller) {
            const send = (payload) => controller.enqueue(new TextEncoder().encode(`data: ${JSON.stringify(payload)}\n\n`));
            const fail = (message) => { send({ type: "error", message }); controller.close(); };
            (async () => {
              let buffer = "";
              let latestPercent = 3;
              send({ type: "progress", percent: 2, message: "Anfrage angenommen" });
              const reader = streamResponse.body.getReader();
              const decoder = new TextDecoder();
              const handleLine = (line) => {
                if (!line.startsWith("data:")) return false;
                let event;
                try { event = JSON.parse(line.slice(5).trim()); } catch { return false; }
                if (event.msg === "estimation" || event.msg === "process_queued") {
                  send({ type: "progress", percent: 3, message: "Wartet auf freie GPU" });
                } else if (event.msg === "process_starts") {
                  latestPercent = Math.max(latestPercent, 8);
                  send({ type: "progress", percent: latestPercent, message: "Modell gestartet" });
                } else if (event.msg === "progress") {
                  const entries = Array.isArray(event.progress_data) ? event.progress_data : [];
                  const values = entries.map(item => Number(item.progress)).filter(value => Number.isFinite(value) && value >= 0);
                  if (values.length) {
                    const actual = Math.max(...values);
                    latestPercent = Math.max(latestPercent, Math.min(96, Math.round(8 + actual * 88)));
                    const description = entries.find(item => item.desc)?.desc;
                    send({ type: "progress", percent: latestPercent, message: typeof description === "string" ? description : "Video wird gerendert" });
                  } else {
                    send({ type: "progress", percent: latestPercent, message: "Video wird gerendert" });
                  }
                } else if (event.msg === "process_completed") {
                  const providerError = event.output?.error;
                  if (event.success === false || providerError) {
                    const detail = typeof providerError === "string"
                      ? providerError
                      : providerError && typeof providerError === "object"
                        ? JSON.stringify(providerError)
                        : (event.title || "Unbekannter Fehler des Videomodells");
                    fail("Hugging Face hat den Auftrag beendet, aber kein Video erzeugt: " + detail);
                    return true;
                  }
                  const outputData = event.output?.data ?? event.output ?? event.data ?? event.result ?? event;
                  const path = extractVideoPath(outputData);
                  if (!path) {
                    const shape = {
                      eventKeys: Object.keys(event),
                      outputType: typeof event.output,
                      outputKeys: event.output && typeof event.output === "object" ? Object.keys(event.output) : null,
                      outputDataType: typeof event.output?.data,
                      topLevelDataType: typeof event.data,
                      resultType: typeof event.result
                    };
                    fail("Das Modell hat den Render abgeschlossen, aber die MP4-Datei wurde in einem nicht unterstützten Ergebnisformat zurückgegeben. Ergebnisstruktur: " + JSON.stringify(shape));
                    return true;
                  }
                  send({ type: "complete", percent: 100, message: "Video fertig", video_url: `/api/video?path=${encodeURIComponent(path)}`, duration, filename: "zypher-studio-video.mp4" });
                  controller.close();
                  return true;
                } else if (event.msg === "process_failed") {
                  fail(event.output?.error || "Die Videogenerierung ist fehlgeschlagen. Möglicherweise ist das kostenlose GPU-Kontingent erschöpft.");
                  return true;
                }
                return false;
              };

              while (true) {
                const { value, done } = await reader.read();
                if (done) break;
                buffer += decoder.decode(value, { stream: true });
                const lines = buffer.split("\n");
                buffer = lines.pop() || "";
                for (const line of lines) if (handleLine(line)) return;
              }
              buffer += decoder.decode();
              if (buffer && handleLine(buffer)) return;
              fail("Die Verbindung zum Videomodell wurde beendet, bevor ein Ergebnis vorlag.");
            })().catch(error => {
              try { fail(error instanceof Error ? error.message : "Unerwarteter Fehler beim Videomodell."); } catch {}
            });
          }
        });
        return new Response(responseBody, { status: 200, headers: sseHeaders });
      } catch (error) {
        return json({ error: error instanceof Error ? error.message : "Unexpected provider error." }, 502);
      }
    }

    return json({ error: "Not found", endpoints: ["/health", "/api/generate", "/api/video"] }, 404);
  }
};
