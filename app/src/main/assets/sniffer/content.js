const seen = new Set();
const scan = () => document.querySelectorAll("track[src]").forEach(t => {
  if (!/^(subtitles|captions)?$/.test(t.getAttribute("kind") || "") || !/^https?:/.test(t.src) || seen.has(t.src)) return;
  seen.add(t.src);
  browser.runtime.sendMessage({ url: t.src, lang: t.label || t.srclang });
});
const videos = () => document.querySelectorAll("video, video source").forEach(v => {
  const url = v.currentSrc || v.src;
  if (!/^https?:/.test(url) || seen.has(url)) return;
  seen.add(url);
  browser.runtime.sendMessage({ video: url });
});
document.addEventListener("loadedmetadata", videos, true);
let wait = 0;
new MutationObserver(() => { wait ||= setTimeout(() => { wait = 0; scan(); videos(); }, 500); })
  .observe(document, { childList: true, subtree: true });
scan();
videos();
