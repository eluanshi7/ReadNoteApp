package com.readnote.app.graph

import org.json.JSONArray

/** 生成知识图谱页面：Canvas 力导向布局，无外部依赖，可离线渲染。 */
object GraphHtml {

    fun build(nodes: JSONArray, edges: JSONArray, heading: String): String {
        val escapedHeading = heading
            .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        return TEMPLATE
            .replace("__HEADING__", escapedHeading)
            .replace("__NODES__", nodes.toString())
            .replace("__EDGES__", edges.toString())
    }

    private const val TEMPLATE = """<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0, user-scalable=no">
<title>__HEADING__</title>
<style>
  html, body { margin: 0; height: 100%; background: #FBF8F3; overflow: hidden;
    font-family: -apple-system, "PingFang SC", "Microsoft YaHei", sans-serif;
    user-select: none; -webkit-user-select: none; }
  #heading { position: fixed; top: 12px; left: 16px; z-index: 5; font-size: 14px;
    color: #6B7280; pointer-events: none; }
  #hint { position: fixed; bottom: 10px; left: 0; right: 0; z-index: 5; font-size: 11px;
    color: #9CA3AF; text-align: center; pointer-events: none; }
  #tip { position: fixed; z-index: 6; background: #1F2328; color: #fff; font-size: 12px;
    padding: 4px 10px; border-radius: 6px; pointer-events: none; display: none;
    max-width: 70vw; }
  canvas { display: block; touch-action: none; }
</style>
</head>
<body>
<div id="heading">__HEADING__</div>
<div id="hint">单指拖动 · 双指捏合缩放 · 点击节点打开笔记 · 双击空白处复位</div>
<div id="tip"></div>
<canvas id="cv"></canvas>
<script>
const NODES = __NODES__;
const EDGES = __EDGES__;
const cv = document.getElementById('cv');
const ctx = cv.getContext('2d');
const tip = document.getElementById('tip');
let W = 0, H = 0, DPR = Math.min(window.devicePixelRatio || 1, 2);

const PALETTE = ['#0F766E','#B45309','#6D28D9','#0369A1','#BE123C','#3F6212','#0E7490','#A21CAF','#C2410C','#1D4ED8'];
const catColor = {};
function colorOf(cat) {
  if (!(cat in catColor)) {
    let h = 0; for (const c of cat) h = (h * 31 + c.charCodeAt(0)) >>> 0;
    catColor[cat] = PALETTE[h % PALETTE.length];
  }
  return catColor[cat];
}

const nodes = NODES.map(n => ({
  ...n,
  x: (Math.random() - 0.5) * 600,
  y: (Math.random() - 0.5) * 600,
  vx: 0, vy: 0,
  r: n.center ? 14 : 6 + Math.min(6, (n.degree || 0)),
}));
const idx = {}; nodes.forEach((n, i) => idx[n.idx] = i);
const links = EDGES.map(e => ({ a: idx[e.a], b: idx[e.b], w: e.w }));

// 力导向布局（预跑 120 轮，再实时微调）
function tick(alpha) {
  const n = nodes.length;
  for (let i = 0; i < n; i++) {
    const a = nodes[i];
    for (let j = i + 1; j < n; j++) {
      const b = nodes[j];
      let dx = b.x - a.x, dy = b.y - a.y;
      let d2 = dx * dx + dy * dy;
      if (d2 < 1) { d2 = 1; dx = Math.random() - 0.5; dy = Math.random() - 0.5; }
      const f = 900 * alpha / d2;
      a.vx -= dx * f; a.vy -= dy * f;
      b.vx += dx * f; b.vy += dy * f;
    }
  }
  for (const l of links) {
    const a = nodes[l.a], b = nodes[l.b];
    const dx = b.x - a.x, dy = b.y - a.y;
    const d = Math.max(10, Math.hypot(dx, dy));
    const target = 90 - Math.min(50, l.w * 6);
    const f = (d - target) * 0.012 * alpha;
    a.vx += dx * f / d * d * 0.01 + dx * f;
    a.vy += dy * f / d * d * 0.01 + dy * f;
    b.vx -= dx * f; b.vy -= dy * f;
  }
  for (const nd of nodes) {
    nd.vx *= 0.82; nd.vy *= 0.82;
    nd.x += Math.max(-12, Math.min(12, nd.vx));
    nd.y += Math.max(-12, Math.min(12, nd.vy));
  }
}

let camX = 0, camY = 0, scale = 1;
function resize() {
  W = window.innerWidth; H = window.innerHeight;
  cv.width = W * DPR; cv.height = H * DPR;
  cv.style.width = W + 'px'; cv.style.height = H + 'px';
}
window.addEventListener('resize', resize);
resize();

function draw() {
  ctx.setTransform(DPR, 0, 0, DPR, 0, 0);
  ctx.clearRect(0, 0, W, H);
  ctx.save();
  ctx.translate(W / 2 + camX, H / 2 + camY);
  ctx.scale(scale, scale);
  ctx.strokeStyle = 'rgba(31,35,40,0.14)';
  for (const l of links) {
    const a = nodes[l.a], b = nodes[l.b];
    ctx.lineWidth = 0.4 + l.w * 0.25;
    ctx.beginPath(); ctx.moveTo(a.x, a.y); ctx.lineTo(b.x, b.y); ctx.stroke();
  }
  ctx.textAlign = 'center';
  for (const nd of nodes) {
    ctx.fillStyle = colorOf(nd.category);
    ctx.beginPath(); ctx.arc(nd.x, nd.y, nd.r, 0, 7); ctx.fill();
    if (nd.center) {
      ctx.strokeStyle = '#1F2328'; ctx.lineWidth = 2;
      ctx.beginPath(); ctx.arc(nd.x, nd.y, nd.r + 4, 0, 7); ctx.stroke();
    }
  }
  for (const nd of nodes) {
    if (nd.center || nd.r >= 7 || scale > 1.4) {
      ctx.fillStyle = 'rgba(31,35,40,0.85)';
      ctx.font = (nd.center ? 'bold 13px' : '11px') + ' sans-serif';
      const label = nd.title.length > 18 ? nd.title.slice(0, 18) + '…' : nd.title;
      ctx.fillText(label, nd.x, nd.y + nd.r + 14);
    }
  }
  ctx.restore();
}

let frame = 0;
function loop() {
  frame++;
  if (frame < 150) tick(frame < 90 ? 1 : 0.4);
  draw();
  requestAnimationFrame(loop);
}
loop();

// 交互：单指平移、双指捏合缩放（围绕两指中点）、点击节点打开、双击空白复位
let mode = 0; // 0=无触摸 1=单指 2=双指
let lastX = 0, lastY = 0, downX = 0, downY = 0, moved = false;
let lastDist = 0, lastTap = 0;

function toWorld(px, py) {
  return [(px - W / 2 - camX) / scale, (py - H / 2 - camY) / scale];
}
function hitNode(px, py) {
  const [wx, wy] = toWorld(px, py);
  for (const nd of nodes) {
    if ((nd.x - wx) ** 2 + (nd.y - wy) ** 2 < (nd.r + 10) ** 2) return nd;
  }
  return null;
}
function tDist(t) {
  return Math.hypot(t[0].clientX - t[1].clientX, t[0].clientY - t[1].clientY);
}
function tMid(t) {
  return [(t[0].clientX + t[1].clientX) / 2, (t[0].clientY + t[1].clientY) / 2];
}
function resetView() { camX = 0; camY = 0; scale = 1; }

cv.addEventListener('touchstart', e => {
  e.preventDefault();
  if (e.touches.length === 1) {
    mode = 1;
    const t = e.touches[0];
    lastX = downX = t.clientX; lastY = downY = t.clientY;
    moved = false;
  } else if (e.touches.length >= 2) {
    mode = 2;
    lastDist = tDist(e.touches);
    moved = true;
  }
}, { passive: false });

cv.addEventListener('touchmove', e => {
  e.preventDefault();
  if (mode === 1 && e.touches.length === 1) {
    const t = e.touches[0];
    camX += t.clientX - lastX; camY += t.clientY - lastY;
    lastX = t.clientX; lastY = t.clientY;
    if (Math.hypot(t.clientX - downX, t.clientY - downY) > 10) moved = true;
  } else if (mode === 2 && e.touches.length >= 2) {
    const d = tDist(e.touches);
    if (lastDist > 0 && d > 0) {
      const [mx, my] = tMid(e.touches);
      const [wx, wy] = toWorld(mx, my);
      scale = Math.max(0.2, Math.min(5, scale * d / lastDist));
      camX = mx - W / 2 - wx * scale;
      camY = my - H / 2 - wy * scale;
    }
    lastDist = d;
  }
}, { passive: false });

cv.addEventListener('touchend', e => {
  e.preventDefault();
  if (e.touches.length === 0) {
    if (mode === 1 && !moved) {
      const now = Date.now();
      const t = e.changedTouches[0];
      const nd = hitNode(t.clientX, t.clientY);
      if (nd) {
        if (window.AndroidGraph) AndroidGraph.openNote(nd.id);
      } else if (now - lastTap < 350) {
        resetView();
      }
      lastTap = now;
    }
    mode = 0;
  } else if (e.touches.length === 1) {
    // 双指抬起一指后重新锚定单指平移，避免画面跳动
    mode = 1;
    const t = e.touches[0];
    lastX = t.clientX; lastY = t.clientY;
    moved = true;
  }
}, { passive: false });

// 鼠标支持（桌面调试）：拖拽平移、滚轮缩放、悬停提示、点击打开
let mDown = false, mMoved = false;
cv.addEventListener('pointerdown', e => {
  if (e.pointerType !== 'mouse') return;
  mDown = true; mMoved = false;
  downX = lastX = e.clientX; downY = lastY = e.clientY;
});
cv.addEventListener('pointermove', e => {
  if (e.pointerType !== 'mouse') return;
  const hover = hitNode(e.clientX, e.clientY);
  if (hover && !mDown) {
    tip.style.display = 'block';
    tip.style.left = (e.clientX + 12) + 'px';
    tip.style.top = (e.clientY + 12) + 'px';
    tip.textContent = hover.title;
  } else tip.style.display = 'none';
  if (mDown) {
    camX += e.clientX - lastX; camY += e.clientY - lastY;
    lastX = e.clientX; lastY = e.clientY;
    if (Math.hypot(e.clientX - downX, e.clientY - downY) > 5) mMoved = true;
  }
});
cv.addEventListener('pointerup', e => {
  if (e.pointerType !== 'mouse') return;
  mDown = false;
  if (!mMoved) {
    const nd = hitNode(e.clientX, e.clientY);
    if (nd && window.AndroidGraph) AndroidGraph.openNote(nd.id);
  }
});
cv.addEventListener('wheel', e => {
  e.preventDefault();
  const [wx, wy] = toWorld(e.clientX, e.clientY);
  scale = Math.max(0.2, Math.min(5, scale * (e.deltaY > 0 ? 0.9 : 1.1)));
  camX = e.clientX - W / 2 - wx * scale;
  camY = e.clientY - H / 2 - wy * scale;
}, { passive: false });
</script>
</body>
</html>
"""
}
