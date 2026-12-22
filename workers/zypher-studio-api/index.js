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
      const prompt = typeof body.prompt === "string" ? body.prompt.trim() : "";
      if (!prompt) return json({ error: "A non-empty prompt is required." }, 400);
      if (prompt.length > 1200) return json({ error: "Prompt is too long (maximum 1200 characters)." }, 400);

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
              null, null,
              512, 704, "text-to-video",
              duration, 9, 42, true, 1, false
            ],
            fn_index: dependency.id,
            session_hash: sessionHash
          })
        });
        if (!joinResponse.ok) return json({ error: `Hugging Face queue returned HTTP ${joinResponse.status}.` }, 502);

        const streamResponse = await fetch(`${SPACE}/gradio_api/queue/data?session_hash=${sessionHash}`, { headers });
        if (!streamResponse.ok) return json({ error: `Hugging Face result stream returned HTTP ${streamResponse.status}.` }, 502);
        const streamText = await streamResponse.text();
        const events = streamText.split("\n").filter(line => line.startsWith("data:")).map(line => {
          try { return JSON.parse(line.slice(5).trim()); } catch { return null; }
        }).filter(Boolean);
        const completed = events.reverse().find(event => event.msg === "process_completed");
        if (!completed) {
          const failed = events.find(event => event.msg === "process_failed");
          return json({ error: failed?.output?.error || "Generation did not complete. The Space may be busy or its free GPU quota may be exhausted." }, 502);
        }

        // Gradio's Video component serializes as { video: FileData, subtitles: ... }.
        // Some Gradio versions may return FileData directly or a URL instead.
        const outputFile = completed.output?.data?.[0];
        const videoFile = outputFile?.video || outputFile?.file || outputFile;
        let path = typeof videoFile === "string" ? videoFile : videoFile?.path;
        if (!path && typeof videoFile?.url === "string") {
          try {
            const fileUrl = new URL(videoFile.url, SPACE);
            const marker = "/gradio_api/file=";
            const index = fileUrl.pathname.indexOf(marker);
            if (index >= 0) path = decodeURIComponent(fileUrl.pathname.slice(index + marker.length));
          } catch {}
        }
        if (!path || !path.startsWith("/tmp/") || path.includes("..")) {
          // Do not expose provider response contents or credentials in the client error.
          return json({
            error: "The model finished, but the returned video file could not be located.",
            output_type: Array.isArray(completed.output?.data) ? typeof completed.output.data[0] : typeof completed.output?.data
          }, 502);
        }
        return json({ ok: true, video_url: `/api/video?path=${encodeURIComponent(path)}`, duration, filename: "zypher-studio-video.mp4" });
      } catch (error) {
        return json({ error: error instanceof Error ? error.message : "Unexpected provider error." }, 502);
      }
    }

    return json({ error: "Not found", endpoints: ["/health", "/api/generate", "/api/video"] }, 404);
  }
};
