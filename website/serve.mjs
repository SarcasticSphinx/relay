// Shows the finished site, as a web server would: npm run build, then npm start (or npm start -- 3411).
// With "wifi" after the port, phones on the same Wi-Fi can open it, too: npm start -- 3411 wifi
import { createServer } from "node:http";
import { readFile } from "node:fs/promises";
import { networkInterfaces } from "node:os";
import { extname, join, normalize } from "node:path";

const root = join(import.meta.dirname, "out"), port = Number(process.argv[2] ?? 3000), wifi = process.argv[3] === "wifi";
const types = { ".html": "text/html; charset=utf-8", ".js": "text/javascript", ".css": "text/css", ".svg": "image/svg+xml", ".png": "image/png", ".jpg": "image/jpeg", ".woff2": "font/woff2", ".mp4": "video/mp4", ".txt": "text/plain" };

createServer(async (ask, reply) => {
  let path;
  try {
    path = decodeURIComponent(new URL(ask.url, "http://x").pathname);
  } catch {
    return reply.writeHead(400).end();
  }
  const file = join(root, normalize(path.endsWith("/") ? path + "index.html" : path));
  try {
    const all = await readFile(file), type = types[extname(file)] ?? "application/octet-stream";
    const range = /^bytes=(\d+)-(\d*)$/.exec(ask.headers.range ?? "");
    if (!range) return reply.writeHead(200, { "content-type": type, "accept-ranges": "bytes" }).end(all);
    const from = Number(range[1]), to = range[2] ? Number(range[2]) : all.length - 1;
    reply.writeHead(206, { "content-type": type, "content-range": `bytes ${from}-${to}/${all.length}` }).end(all.subarray(from, to + 1));
  } catch {
    // Without the slash at the end it is the same page.
    if (!extname(path) && !path.endsWith("/")) return reply.writeHead(308, { location: path + "/" }).end();
    reply.writeHead(404, { "content-type": types[".html"] }).end(await readFile(join(root, "404.html")));
  }
}).listen(port, wifi ? "0.0.0.0" : "127.0.0.1", () => {
  console.log(`http://localhost:${port}`);
  if (wifi) for (const a of Object.values(networkInterfaces()).flat()) if (a.family === "IPv4" && !a.internal) console.log(`http://${a.address}:${port}`);
});
