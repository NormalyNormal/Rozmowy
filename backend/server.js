const http = require('node:http');
const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');

const PORT = Number(process.env.PORT || 3000);
const HOST = process.env.HOST || '0.0.0.0';
const DATA_FILE = path.join(__dirname, 'data', 'messages.json');
let messages = [];

try { messages = JSON.parse(fs.readFileSync(DATA_FILE, 'utf8')); if (!Array.isArray(messages)) messages = []; }
catch { messages = []; }

function save() {
  fs.mkdirSync(path.dirname(DATA_FILE), { recursive: true });
  const tmp = `${DATA_FILE}.tmp`;
  fs.writeFileSync(tmp, JSON.stringify(messages, null, 2));
  fs.renameSync(tmp, DATA_FILE);
}
function json(res, status, value) {
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store', 'Access-Control-Allow-Origin': '*' });
  res.end(JSON.stringify(value));
}
function readBody(req) {
  return new Promise((resolve, reject) => {
    let body = '';
    req.on('data', chunk => { body += chunk; if (body.length > 16_000) reject(new Error('Za duże żądanie')); });
    req.on('end', () => { try { resolve(JSON.parse(body || '{}')); } catch { reject(new Error('Nieprawidłowy JSON')); } });
    req.on('error', reject);
  });
}

http.createServer(async (req, res) => {
  const url = new URL(req.url, `http://${req.headers.host || 'localhost'}`);
  if (req.method === 'GET' && url.pathname === '/') return json(res, 200, { status: 'ok', service: 'Rozmowy API' });
  if (req.method === 'GET' && url.pathname === '/api/messages') return json(res, 200, messages.slice(-500));
  if (req.method === 'POST' && url.pathname === '/api/messages') {
    try {
      const body = await readBody(req);
      const text = typeof body.text === 'string' ? body.text.trim() : '';
      const author = typeof body.author === 'string' ? body.author.trim().slice(0, 32) : '';
      if (!text || text.length > 2000) return json(res, 400, { error: 'Wiadomość musi mieć od 1 do 2000 znaków.' });
      if (!author) return json(res, 400, { error: 'Podaj nazwę użytkownika.' });
      const message = { id: crypto.randomUUID(), author, text, createdAt: new Date().toISOString() };
      messages.push(message); if (messages.length > 500) messages = messages.slice(-500);
      save(); return json(res, 201, message);
    } catch (error) { return json(res, 400, { error: error.message || 'Nie udało się wysłać wiadomości.' }); }
  }
  json(res, 404, { error: 'Nie znaleziono endpointu' });
}).listen(PORT, HOST, () => console.log(`Backend Rozmowy działa na porcie ${PORT} (${HOST})`));
