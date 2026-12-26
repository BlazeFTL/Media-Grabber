const filter = { urls: ["<all_urls>"] }, sent = new Map();
browser.webRequest.onSendHeaders.addListener(d => {
  sent.set(d.requestId, Object.fromEntries(d.requestHeaders
    .filter(h => /^(referer|origin|user-agent|cookie)$/i.test(h.name)).map(h => [h.name, h.value])));
  if (sent.size > 500) sent.delete(sent.keys().next().value);
}, filter, ["requestHeaders"]);
async function pageOf(d) {
  if (d.tabId >= 0) try {
    const { url } = await browser.tabs.get(d.tabId);
    if (/^https?:/.test(url)) return url;
  } catch {}
  return d.frameAncestors?.length ? d.frameAncestors.at(-1).url : d.documentUrl || d.originUrl || d.url;
}
browser.webRequest.onHeadersReceived.addListener(async d => {
  if (d.statusCode >= 300) return;
  const h = n => d.responseHeaders.find(x => x.name.toLowerCase() === n)?.value || "";
  const type = h("content-type").toLowerCase(), path = d.url.split("?")[0];
  const part = /&byte(start|end)=/.test(d.url);
  const hls = type.includes("mpegurl") || /\.m3u8$/i.test(path);
  const file = !hls && (type.startsWith("video/") || part && type.startsWith("audio/mp4")) && !type.includes("mp2t") && !/\.(ts|m4s)$/i.test(path) && !d.url.includes("range=");
  const sub = !hls && !file && (/\.(srt|vtt|ass|ssa|ttml)$/i.test(path) || /text\/vtt|subrip|ttml/.test(type)) && !/thumb|sprite|preview|storyboard|chapter/i.test(path);
  if (!hls && !file && !sub) return;
  const size = file && !part ? Number(h("content-range").split("/")[1] || h("content-length")) || 0 : 0;
  if (size && size < 500000) return;
  const headers = JSON.stringify(sent.get(d.requestId) || {});
  const page = await pageOf(d);
  browser.runtime.sendNativeMessage("browser", { url: d.url.replace(/&byte(start|end)=\d+/g, ""), page, size, hls, sub, headers });
}, filter, ["responseHeaders"]);
browser.runtime.onMessage.addListener((m, s) => {
  if (m.video) {
    browser.runtime.sendNativeMessage("browser", { url: m.video.replace(/&byte(start|end)=\d+/g, ""),
      page: s.tab?.url || s.url, size: 0, hls: /\.m3u8(\?|$)/i.test(m.video),
      headers: JSON.stringify({ Referer: s.url, "User-Agent": navigator.userAgent }) });
  } else browser.runtime.sendNativeMessage("browser", { url: m.url, lang: m.lang, sub: true,
    page: s.tab?.url || s.url, headers: JSON.stringify({ Referer: s.url }) });
});
