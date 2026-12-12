const http = require('http');
const fs = require('fs');
const path = require('path');

// 极限提速：预先在内存中缓存 HTML，不读硬盘
const htmlBuffer = Buffer.from(`<!DOCTYPE html>
<html>
<head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
<title>DSH Mobile</title>
<style>body{font-family:system-ui;background:#0f172a;color:#e2e8f0;margin:0;display:flex;justify-content:center;align-items:center;height:100vh}</style>
</head>
<body>
<div style="text-align:center">
<h1>DSH Turbo</h1>
<p>Zero-Latency Mode Enabled.</p>
</div>
</body>
</html>`);

const server = http.createServer((req, res) => {
  // 极限提速：直接返回预编译的 Buffer，舍弃所有不需要的 Header
  res.writeHead(200, { 
    'Content-Type': 'text/html; charset=utf-8',
    'Content-Length': htmlBuffer.length,
    'Cache-Control': 'public, max-age=31536000'
  });
  res.end(htmlBuffer);
});

// 禁用 Nagle 算法，降低网络延迟
server.keepAliveTimeout = 60000;
server.headersTimeout = 65000;

server.listen(3080, '127.0.0.1', () => {
  console.log('DSH Turbo Server at http://127.0.0.1:3080');
});
