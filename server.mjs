import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import os from 'node:os';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const PORT = Number(process.env.PORT || 8088);

const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.js': 'application/javascript; charset=utf-8',
  '.json': 'application/manifest+json; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.ico': 'image/x-icon',
  '.ics': 'text/calendar; charset=utf-8',
  '.apk': 'application/vnd.android.package-archive',
  '.zip': 'application/zip'
};

function getLanAddresses() {
  const nets = os.networkInterfaces();
  const ips = [];
  for (const name of Object.keys(nets)) {
    for (const net of nets[name] || []) {
      if (net.family === 'IPv4' && !net.internal) {
        ips.push({ name, address: net.address });
      }
    }
  }
  return ips;
}

const server = http.createServer((req, res) => {
  const urlPath = (req.url || '/').split('?')[0];
  let filePath = path.join(__dirname, urlPath === '/' ? 'index.html' : urlPath);

  if (!filePath.startsWith(__dirname)) {
    res.writeHead(403);
    res.end('Forbidden');
    return;
  }

  fs.readFile(filePath, (err, data) => {
    if (err) {
      res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
      res.end('Not Found');
      return;
    }
    const ext = path.extname(filePath).toLowerCase();
    const headers = {
      'Content-Type': MIME[ext] || 'application/octet-stream',
      'Cache-Control': 'no-cache'
    };
    if (ext === '.apk') {
      headers['Content-Disposition'] = "attachment; filename=\"qinghuan.apk\"; filename*=UTF-8''%E8%BD%BB%E5%94%A4.apk";
    }
    res.writeHead(200, headers);
    res.end(data);
  });
});

server.listen(PORT, '0.0.0.0', () => {
  const ips = getLanAddresses();
  console.log('\n======================================================');
  console.log('  轻唤 · iPhone 本地提醒服务已启动！');
  console.log('======================================================');
  console.log(`  电脑本机预览：http://localhost:${PORT}`);
  if (ips.length > 0) {
    console.log('\n  📱 请确保 iPhone 与电脑连接同一个 Wi-Fi，用 Safari 打开：');
    ips.forEach((item) => {
      console.log(`     -> http://${item.address}:${PORT}   (${item.name})`);
    });
  }
  console.log('\n  ✨ 安装到 iPhone 桌面步骤：');
  console.log('     1. 用 iPhone 自带 Safari 浏览器打开上方网址');
  console.log('     2. 点击屏幕底部中间的「分享」按钮');
  console.log('     3. 下滑点击「添加到主屏幕」-> 右上角「添加」');
  console.log('     4. 桌面出现「轻唤」图标，之后可直接打开使用！');
  console.log('======================================================\n');
});
