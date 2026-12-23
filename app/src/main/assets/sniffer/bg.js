browser.webRequest.onHeadersReceived.addListener(d => {
  const h = n => d.responseHeaders.find(x => x.name.toLowerCase() === n)?.value || "";
  const type = h("content-type").toLowerCase(), path = d.url.split("?")[0];
  const stream = /mpegurl|dash\+xml/.test(type) || /\.(m3u8|mpd)$/i.test(path);
  const file = type.startsWith("video/") && !type.includes("mp2t") && !/\.(ts|m4s)$/i.test(path) && !d.url.includes("range=");
  if (!stream && !file) return;
  const size = file ? Number(h("content-range").split("/")[1] || h("content-length")) || 0 : 0;
  if (size && size < 500000) return;
  const page = d.frameAncestors?.length ? d.frameAncestors.at(-1).url : d.documentUrl || d.originUrl || d.url;
  browser.runtime.sendNativeMessage("browser", { url: d.url, page, size });
}, { urls: ["<all_urls>"] }, ["responseHeaders"]);
