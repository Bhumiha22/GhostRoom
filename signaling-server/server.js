'use strict';

const http = require('http');
const { WebSocketServer, WebSocket } = require('ws');

const PORT = Number(process.env.PORT || 8080);
const MAX_PAYLOAD_BYTES = 64 * 1024;
const MAX_PEERS_PER_ROOM = 2;
const MAX_ROOMS = 10000;
const HEARTBEAT_MS = 25000;
const RATE_WINDOW_MS = 5000;
const MAX_MSGS_PER_WINDOW = 80;

// In-memory room registry only — zero disk writes, zero logging of messages or IPs.
const rooms = new Map();

const server = http.createServer((req, res) => {
  if (req.url === '/health') {
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ ok: true, rooms: rooms.size }));
    return;
  }
  res.writeHead(200, { 'Content-Type': 'text/plain' });
  res.end('GhostRoom zero-knowledge signaling relay is running.\n');
});

const wss = new WebSocketServer({
  server,
  maxPayload: MAX_PAYLOAD_BYTES,
  perMessageDeflate: false,
});

function sanitizeRoomId(rawUrl) {
  try {
    const parsed = new URL(rawUrl, 'http://localhost');
    const room = (parsed.searchParams.get('room') || '').trim();
    if (!/^[A-Za-z0-9_-]{6,80}$/.test(room)) return null;
    return room;
  } catch {
    return null;
  }
}

wss.on('connection', (ws, req) => {
  const roomId = sanitizeRoomId(req.url || '/');
  if (!roomId) {
    ws.close(1008, 'invalid room');
    return;
  }

  let room = rooms.get(roomId);
  if (!room) {
    if (rooms.size >= MAX_ROOMS) {
      ws.close(1013, 'server full');
      return;
    }
    room = new Set();
    rooms.set(roomId, room);
  }

  // Prune any dead sockets before enforcing the 1-on-1 room cap.
  for (const peer of room) {
    if (peer.readyState !== WebSocket.OPEN && peer.readyState !== WebSocket.CONNECTING) {
      room.delete(peer);
    }
  }
  if (room.size >= MAX_PEERS_PER_ROOM) {
    const oldest = room.values().next().value;
    if (oldest) {
      room.delete(oldest);
      try { oldest.close(1000, 'replaced'); } catch {}
    }
  }

  room.add(ws);
  ws.isAlive = true;
  ws.windowStart = Date.now();
  ws.msgCount = 0;

  ws.on('pong', () => {
    ws.isAlive = true;
  });

  ws.on('message', (data, isBinary) => {
    if (isBinary) return;
    const now = Date.now();
    if (now - ws.windowStart > RATE_WINDOW_MS) {
      ws.windowStart = now;
      ws.msgCount = 0;
    }
    ws.msgCount += 1;
    if (ws.msgCount > MAX_MSGS_PER_WINDOW) {
      ws.close(1008, 'rate limit');
      return;
    }

    const messageText = data.toString('utf8');
    // Blindly forward only to the other peer in the same room hash; never parse or log content.
    for (const peer of room) {
      if (peer !== ws && peer.readyState === WebSocket.OPEN) {
        peer.send(messageText);
      }
    }
  });

  ws.on('close', () => {
    room.delete(ws);
    if (room.size === 0) {
      rooms.delete(roomId);
    }
  });

  ws.on('error', () => {
    room.delete(ws);
    if (room.size === 0) {
      rooms.delete(roomId);
    }
  });
});

const heartbeat = setInterval(() => {
  for (const [roomId, room] of rooms.entries()) {
    for (const ws of room) {
      if (!ws.isAlive) {
        room.delete(ws);
        ws.terminate();
        continue;
      }
      ws.isAlive = false;
      try { ws.ping(); } catch {}
    }
    if (room.size === 0) {
      rooms.delete(roomId);
    }
  }
}, HEARTBEAT_MS);

wss.on('close', () => clearInterval(heartbeat));

server.listen(PORT, '0.0.0.0', () => {
  console.log(`GhostRoom relay listening on port ${PORT}`);
});
