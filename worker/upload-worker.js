/**
 * Cloudflare Worker: No-login device request uploader for AirBridge.
 * Environment variables required:
 *   GITHUB_TOKEN  - Fine-grained PAT with Issues (write) & Contents (write) on limoest/AirBridge
 *   GITHUB_REPO   - e.g. "limoest/AirBridge"
 *   REQUEST_TAG   - Release tag used to store probe archives, e.g. "device-requests"
 */
export default {
  async fetch(request, env) {
    if (request.method !== "POST") {
      return new Response("Method Not Allowed", { status: 405 });
    }
    const device = request.headers.get("X-AirBridge-Device") || "unknown";
    const model = request.headers.get("X-AirBridge-Model") || "Android";
    const kernel = request.headers.get("X-AirBridge-Kernel") || "unknown";
    const chipset = request.headers.get("X-AirBridge-Chipset") || "unknown";

    const bytes = await request.arrayBuffer();
    if (bytes.byteLength === 0 || bytes.byteLength > 25 * 1024 * 1024) {
      return new Response(JSON.stringify({ error: "Invalid payload size (max 25MB)" }), {
        status: 400,
        headers: { "Content-Type": "application/json" },
      });
    }

    const repo = env.GITHUB_REPO || "limoest/AirBridge";
    const tag = env.REQUEST_TAG || "device-requests";
    const ghHeaders = {
      Authorization: `Bearer ${env.GITHUB_TOKEN}`,
      Accept: "application/vnd.github+json",
      "User-Agent": "AirBridge-Request-Worker",
    };

    // 1. Ensure a holding release exists for uploaded probe packs
    let releaseRes = await fetch(`https://api.github.com/repos/${repo}/releases/tags/${tag}`, {
      headers: ghHeaders,
    });
    let release;
    if (releaseRes.status === 404) {
      const createRes = await fetch(`https://api.github.com/repos/${repo}/releases`, {
        method: "POST",
        headers: { ...ghHeaders, "Content-Type": "application/json" },
        body: JSON.stringify({
          tag_name: tag,
          name: "Community Device Adaptation Requests",
          body: "Automated storage for no-login device probe archives uploaded from AirBridge app.",
          prerelease: true,
        }),
      });
      if (!createRes.ok) {
        return new Response(await createRes.text(), { status: 502 });
      }
      release = await createRes.json();
    } else {
      release = await releaseRes.json();
    }

    // 2. Upload the .tar.gz probe archive to the release
    const safeDev = device.replace(/[^a-zA-Z0-9._-]/g, "_");
    const assetName = `airbridge-request-${safeDev}-${Date.now()}.tar.gz`;
    const uploadUrl = release.upload_url.replace("{?name,label}", `?name=${encodeURIComponent(assetName)}`);
    const assetRes = await fetch(uploadUrl, {
      method: "POST",
      headers: {
        ...ghHeaders,
        "Content-Type": "application/gzip",
      },
      body: bytes,
    });
    if (!assetRes.ok) {
      return new Response(await assetRes.text(), { status: 502 });
    }
    const asset = await assetRes.json();

    // 3. Open a formatted GitHub Issue for the maintainer
    const issueRes = await fetch(`https://api.github.com/repos/${repo}/issues`, {
      method: "POST",
      headers: { ...ghHeaders, "Content-Type": "application/json" },
      body: JSON.stringify({
        title: `[适配申请] ${model} (${device}) - ${chipset}`,
        labels: ["device-request"],
        body: [
          `### 机型硬件信息`,
          `- **型号**: ${model} (\`${device}\`)`,
          `- **无线芯片**: \`${chipset}\``,
          `- **内核版本**: \`${kernel}\``,
          ``,
          `### 适配探测包`,
          `- 下载链接: [${assetName}](${asset.browser_download_url}) (${(bytes.byteLength / 1e6).toFixed(2)} MB)`,
          ``,
          `_Submitted anonymously via AirBridge App._`,
        ].join("\n"),
      }),
    });
    const issue = await issueRes.json();
    return new Response(
      JSON.stringify({
        ok: issueRes.ok,
        issueUrl: issue.html_url || null,
        assetUrl: asset.browser_download_url,
      }),
      { status: issueRes.ok ? 200 : 502, headers: { "Content-Type": "application/json" } }
    );
  },
};
