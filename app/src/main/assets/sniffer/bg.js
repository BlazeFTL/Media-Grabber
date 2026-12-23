const filter = { urls: ["<all_urls>"] }, sent = new Map();
browser.webRequest.onSendHeaders.addListener(d => {
  sent.set(d.requestId, Object.fromEntries(d.requestHeaders
    .filter(h => /^(referer|origin|user-agent|cookie)$/i.test(h.name)).map(h => [h.name, h.value])));
  if (sent.size > 500) sent.delete(sent.keys().next().value);
}, filter, ["requestHeaders"]);
browser.webRequest.onHeadersReceived.addListener(d => {
  if (d.statusCode >= 300) return;
  const h = n => d.responseHeaders.find(x => x.name.toLowerCase() === n)?.value || "";
  const type = h("content-type").toLowerCase(), path = d.url.split("?")[0];
  const hls = type.includes("mpegurl") || /\.m3u8$/i.test(path);
  const file = !hls && type.startsWith("video/") && !type.includes("mp2t") && !/\.(ts|m4s)$/i.test(path) && !d.url.includes("range=");
  if (!hls && !file) return;
  const size = file ? Number(h("content-range").split("/")[1] || h("content-length")) || 0 : 0;
  if (size && size < 500000) return;
  const page = d.frameAncestors?.length ? d.frameAncestors.at(-1).url : d.documentUrl || d.originUrl || d.url;
  browser.runtime.sendNativeMessage("browser", { url: d.url, page, size, hls, headers: JSON.stringify(sent.get(d.requestId) || {}) });
}, filter, ["responseHeaders"]);
