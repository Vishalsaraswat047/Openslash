import http from 'http';
import fs from 'fs';
import path from 'path';
const root = path.resolve('.');
const port = Number(process.argv[2] || 4173);
const types = { '.html':'text/html; charset=utf-8', '.css':'text/css; charset=utf-8', '.js':'text/javascript; charset=utf-8', '.json':'application/json', '.png':'image/png', '.jpg':'image/jpeg', '.svg':'image/svg+xml', '.woff2':'font/woff2', '.obj':'text/plain; charset=utf-8', '.ico':'image/x-icon' };
http.createServer((req, res) => {
  let urlPath = decodeURIComponent((req.url || '/').split('?')[0]);
  if (urlPath.endsWith('/')) urlPath += 'index.html';
  const file = path.join(root, urlPath);
  if (!file.startsWith(root)) { res.writeHead(403); return res.end('forbidden'); }
  // A folder requested without a trailing slash (e.g. /virtual-ring) → redirect to /virtual-ring/
  try {
    if (fs.statSync(file).isDirectory()) { res.writeHead(301, { Location: urlPath + '/' }); return res.end(); }
  } catch (e) {}
  fs.readFile(file, (err, data) => {
    if (err) { res.writeHead(404, {'Content-Type':'text/plain'}); return res.end('not found'); }
    res.writeHead(200, {'Content-Type': types[path.extname(file)] || 'application/octet-stream', 'Cache-Control':'no-store'});
    res.end(data);
  });
}).listen(port, () => console.log('serving ' + root + ' on http://localhost:' + port));
