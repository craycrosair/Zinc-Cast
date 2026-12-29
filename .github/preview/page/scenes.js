// Placeholder pictures, drawn here. Each one is a small film: p (0 to 1) is the place in it, s the seconds,
// so a preview while scrubbing really shows another moment.
const SCENES = (() => {
  const rnd = (n) => { const x = Math.sin(n * 127.1) * 43758.5453; return x - Math.floor(x); };
  const mix = (a, b, t) => {
    const h = (c) => [1, 3, 5].map((i) => parseInt(c.slice(i, i + 2), 16));
    const [x, y] = [h(a), h(b)];
    return `rgb(${x.map((v, i) => Math.round(v + (y[i] - v) * Math.max(0, Math.min(1, t)))).join(',')})`;
  };
  const sky = (c, w, h, a, b, to = 1) => { const g = c.createLinearGradient(0, 0, 0, h * to); g.addColorStop(0, a); g.addColorStop(1, b); c.fillStyle = g; c.fillRect(0, 0, w, h); };
  const glow = (c, x, y, r, col, a = 1) => { const g = c.createRadialGradient(x, y, 0, x, y, r); g.addColorStop(0, col); g.addColorStop(1, 'rgba(0,0,0,0)'); c.save(); c.globalAlpha = a; c.globalCompositeOperation = 'lighter'; c.fillStyle = g; c.fillRect(x - r, y - r, r * 2, r * 2); c.restore(); };
  const poly = (c, pts, col) => { c.fillStyle = col; c.beginPath(); pts.forEach(([x, y], i) => (i ? c.lineTo(x, y) : c.moveTo(x, y))); c.closePath(); c.fill(); };
  const hills = (c, w, h, base, amp, seed, col, shift = 0) => {
    c.fillStyle = col; c.beginPath(); c.moveTo(0, h);
    for (let x = 0; x <= w + 4; x += Math.max(2, w / 90)) {
      const u = x / w * 6 + shift + seed;
      c.lineTo(x, h * base - h * amp * (0.55 * Math.sin(u) + 0.3 * Math.sin(u * 2.3 + seed) + 0.15 * Math.sin(u * 5.1)));
    }
    c.lineTo(w, h); c.closePath(); c.fill();
  };
  const person = (c, x, y, k, col, skin = '#d9a07a') => {
    c.fillStyle = col; c.beginPath(); c.moveTo(x - k * 1.25, y); c.quadraticCurveTo(x - k * 1.2, y - k * 1.9, x, y - k * 1.95); c.quadraticCurveTo(x + k * 1.2, y - k * 1.9, x + k * 1.25, y); c.fill();
    c.fillStyle = skin; c.fillRect(x - k * 0.24, y - k * 2.3, k * 0.48, k * 0.55); c.beginPath(); c.ellipse(x, y - k * 2.75, k * 0.56, k * 0.7, 0, 0, 7); c.fill();
    c.fillStyle = '#1d1512'; c.beginPath(); c.ellipse(x, y - k * 3.05, k * 0.62, k * 0.5, 0, Math.PI, 0); c.fill();
  };

  const S = {
    harbour(c, w, h, p, s) {
      sky(c, w, h, mix('#0b1a33', '#2a2350', p * 1.4), mix('#275078', '#e0764a', p * 1.3), 0.62);
      for (let i = 0; i < 46; i++) { c.globalAlpha = (0.3 + rnd(i) * 0.6) * (1 - p * 0.9); c.fillStyle = '#fff'; c.fillRect(rnd(i + 9) * w, rnd(i + 70) * h * 0.4, h / 170, h / 170); }
      c.globalAlpha = 1;
      const mx = w * (0.18 + p * 0.55), my = h * (0.3 - Math.sin(p * 3.1) * 0.14);
      glow(c, mx, my, h * 0.34, '#f6dcae', 0.5); c.fillStyle = '#fdf0d2'; c.beginPath(); c.arc(mx, my, h * 0.055, 0, 7); c.fill();
      hills(c, w, h, 0.6, 0.05, 2, '#16263f'); 
      c.fillStyle = mix('#0d1f38', '#4a2f4b', p); c.fillRect(0, h * 0.62, w, h * 0.38);
      for (let i = 0; i < 26; i++) { const y = h * (0.63 + rnd(i) * 0.36), l = w * (0.03 + rnd(i + 3) * 0.08) * (y / h); c.globalAlpha = 0.35; c.fillStyle = i % 3 ? '#7fa3c4' : '#f6c58a'; c.fillRect((mx + (rnd(i + 5) - 0.5) * w * 0.3 + Math.sin(s * 1.4 + i) * 4) - l / 2, y, l, h * 0.006); }
      c.globalAlpha = 1;
      const lx = w * 0.84; poly(c, [[w * 0.68, h * 0.66], [w * 0.76, h * 0.56], [w, h * 0.52], [w, h * 0.7]], '#0a1322');
      poly(c, [[lx - h * 0.045, h * 0.56], [lx - h * 0.028, h * 0.24], [lx + h * 0.028, h * 0.24], [lx + h * 0.045, h * 0.56]], '#e9e2d6');
      c.fillStyle = '#c04a2b'; c.fillRect(lx - h * 0.037, h * 0.36, h * 0.074, h * 0.06); c.fillStyle = '#1b2436'; c.fillRect(lx - h * 0.04, h * 0.2, h * 0.08, h * 0.045);
      const a = s * 0.7; c.save(); c.globalCompositeOperation = 'lighter'; const g = c.createLinearGradient(lx, 0, lx - w * 0.8, 0); g.addColorStop(0, 'rgba(255,226,160,.55)'); g.addColorStop(1, 'rgba(255,226,160,0)');
      const sp = Math.sin(a) * h * 0.16; poly(c, [[lx, h * 0.222], [lx - w * 0.85, h * 0.1 + sp], [lx - w * 0.85, h * 0.3 + sp]], g); c.restore(); glow(c, lx, h * 0.22, h * 0.14, '#ffdf9a', 0.9);
      const bx = w * (0.9 - p * 0.75), by = h * 0.76 + Math.sin(s * 1.6) * h * 0.006;
      poly(c, [[bx - h * 0.17, by], [bx + h * 0.17, by], [bx + h * 0.12, by + h * 0.06], [bx - h * 0.12, by + h * 0.06]], '#c4502d'); c.fillStyle = '#f0e7da'; c.fillRect(bx - h * 0.05, by - h * 0.075, h * 0.11, h * 0.075); c.fillStyle = '#ffd98a'; c.fillRect(bx - h * 0.035, by - h * 0.055, h * 0.03, h * 0.03); c.fillRect(bx + h * 0.012, by - h * 0.055, h * 0.03, h * 0.03);
      c.strokeStyle = '#0a1322'; c.lineWidth = h * 0.006; c.beginPath(); c.moveTo(bx - h * 0.09, by); c.lineTo(bx - h * 0.09, by - h * 0.17); c.stroke();
    },
    ridge(c, w, h, p) {
      sky(c, w, h, mix('#27405f', '#5d8fb8', p), mix('#f0a36b', '#f3e2c2', p), 0.75);
      const sx = w * (0.2 + p * 0.6), sy = h * (0.52 - Math.sin(p * 2.6) * 0.34); glow(c, sx, sy, h * 0.5, '#ffdca0', 0.7); c.fillStyle = '#fff3d6'; c.beginPath(); c.arc(sx, sy, h * 0.05, 0, 7); c.fill();
      hills(c, w, h, 0.52, 0.13, 1.2, mix('#8a6f86', '#9fb3c2', p), p * 0.5); hills(c, w, h, 0.62, 0.12, 4.1, mix('#5a4a68', '#6f8c9a', p), p * 1.1);
      hills(c, w, h, 0.76, 0.1, 7.7, mix('#352f4a', '#3f6266', p), p * 2); hills(c, w, h, 0.92, 0.07, 3.3, mix('#1a1a2c', '#1d3a38', p), p * 3.4);
      const x = w * (0.3 + 0.2 * Math.sin(p * 9)), y = h * 0.86; c.strokeStyle = '#0c0f18'; c.lineWidth = h * 0.012; c.fillStyle = '#e2572b'; c.beginPath(); c.arc(x, y - h * 0.115, h * 0.02, 0, 7); c.fill(); c.fillRect(x - h * 0.018, y - h * 0.095, h * 0.036, h * 0.055); c.beginPath(); c.moveTo(x, y - h * 0.045); c.lineTo(x - h * 0.02, y); c.moveTo(x, y - h * 0.045); c.lineTo(x + h * 0.022, y); c.stroke();
    },
    market(c, w, h, p, s) {
      sky(c, w, h, '#190f22', '#3a1c2c');
      for (let i = 0; i < 7; i++) { const x = ((i * 0.19 - p * 0.9 + 3) % 1.3 - 0.12) * w, d = h * (0.34 + rnd(i) * 0.12); c.fillStyle = ['#2b1a35', '#35203a', '#241a33'][i % 3]; c.fillRect(x, h * 0.86 - d * 1.5, w * 0.2, d * 1.5); for (let k = 0; k < 6; k++) { c.fillStyle = rnd(i * 9 + k) > 0.45 ? '#f7c873' : '#54344a'; c.fillRect(x + w * (0.02 + (k % 3) * 0.055), h * 0.86 - d * 1.4 + Math.floor(k / 3) * h * 0.13, w * 0.03, h * 0.07); } }
      for (let i = 0; i < 9; i++) { const x = ((i * 0.15 - p * 1.8 + 6) % 1.35 - 0.15) * w, y = h * (0.24 + 0.05 * Math.sin(i * 1.7)), col = ['#ff7a3c', '#ffd16b', '#f2506a'][i % 3]; glow(c, x, y, h * 0.2, col, 0.6); c.fillStyle = col; c.beginPath(); c.ellipse(x, y, h * 0.04, h * 0.05, Math.sin(s + i) * 0.1, 0, 7); c.fill(); }
      for (let i = 0; i < 4; i++) { const x = ((i * 0.36 - p * 2.6 + 9) % 1.44 - 0.3) * w, bw = w * 0.27; glow(c, x + bw / 2, h * 0.62, h * 0.34, '#ffb35c', 0.45); for (let k = 0; k < 8; k++) { c.fillStyle = k % 2 ? '#f4ead9' : ['#d0492a', '#2f7f79', '#c98a1e', '#8d3560'][i]; c.fillRect(x + (bw / 8) * k, h * 0.47, bw / 8 + 1, h * 0.09); } c.fillStyle = '#4a2c25'; c.fillRect(x, h * 0.74, bw, h * 0.26); for (let k = 0; k < 9; k++) { c.fillStyle = ['#e2752e', '#c9b037', '#7f9a3b', '#b23a35'][(k + i) % 4]; c.beginPath(); c.arc(x + (bw / 9) * (k + 0.5), h * 0.735, h * 0.026, 0, 7); c.fill(); } person(c, x + bw * 0.5, h * 0.74, h * 0.055, ['#375a7f', '#7b3b55', '#4b6b3e', '#a35a2a'][i]); }
      c.fillStyle = '#120b18'; for (let i = 0; i < 5; i++) { const x = ((i * 0.27 + p * 1.6 + s * 0.012) % 1.3 - 0.15) * w; c.beginPath(); c.arc(x, h * 0.72, h * 0.07, 0, 7); c.fill(); c.beginPath(); c.ellipse(x, h * 0.99, h * 0.13, h * 0.2, 0, 0, 7); c.fill(); }
    },
    road(c, w, h, p, s) {
      sky(c, w, h, mix('#3f86a8', '#33265a', p), mix('#f7d9a0', '#f2703d', p), 0.6); const sy = h * (0.18 + p * 0.33); glow(c, w * 0.62, sy, h * 0.5, '#ffcf87', 0.7); c.fillStyle = '#fff0c9'; c.beginPath(); c.arc(w * 0.62, sy, h * 0.07, 0, 7); c.fill();
      poly(c, [[0, h * 0.56], [0, h * 0.4], [w * 0.14, h * 0.37], [w * 0.18, h * 0.5], [w * 0.3, h * 0.56]], mix('#b5654a', '#5b2f4f', p)); poly(c, [[w * 0.72, h * 0.56], [w * 0.76, h * 0.44], [w * 0.92, h * 0.42], [w * 0.96, h * 0.56]], mix('#a85a44', '#4d2947', p));
      c.fillStyle = mix('#d9995a', '#7a3f45', p); c.fillRect(0, h * 0.55, w, h * 0.45);
      const vx = w * (0.5 + 0.06 * Math.sin(p * 20)); poly(c, [[vx - w * 0.008, h * 0.55], [vx + w * 0.008, h * 0.55], [w * 0.95, h], [w * 0.05, h]], '#33303a');
      for (let i = 0; i < 7; i++) { const k = ((i / 7 + s * 0.35) % 1) ** 2.6, y = h * (0.55 + 0.45 * k), x = vx + (w * 0.5 - vx) * k; poly(c, [[x - w * 0.012 * k, y], [x + w * 0.012 * k, y], [x + w * 0.016 * k, y + h * 0.07 * k], [x - w * 0.016 * k, y + h * 0.07 * k]], '#f3d9a2'); }
      const cx = w * 0.57, cy = h * 0.77, u = h * 0.13; c.fillStyle = 'rgba(0,0,0,.35)'; c.beginPath(); c.ellipse(cx, cy + u * 0.72, u * 1.25, u * 0.16, 0, 0, 7); c.fill(); poly(c, [[cx - u * 0.75, cy - u * 0.05], [cx - u * 0.52, cy - u * 0.66], [cx + u * 0.52, cy - u * 0.66], [cx + u * 0.75, cy - u * 0.05]], '#20303d'); c.fillStyle = '#d8582b'; c.beginPath(); c.roundRect(cx - u * 1.05, cy - u * 0.1, u * 2.1, u * 0.65, u * 0.14); c.fill(); c.fillStyle = '#ff9c7a'; c.fillRect(cx - u * 0.95, cy + u * 0.08, u * 0.34, u * 0.16); c.fillRect(cx + u * 0.61, cy + u * 0.08, u * 0.34, u * 0.16); c.fillStyle = '#15151b'; c.fillRect(cx - u * 0.9, cy + u * 0.5, u * 0.36, u * 0.25); c.fillRect(cx + u * 0.54, cy + u * 0.5, u * 0.36, u * 0.25); c.fillStyle = '#eee'; c.fillRect(cx - u * 0.25, cy + u * 0.18, u * 0.5, u * 0.18);
    },
    forest(c, w, h, p, s) {
      sky(c, w, h, mix('#c8d9bd', '#7fa08a', p), mix('#e8ecc7', '#a9bf93', p)); glow(c, w * (0.3 + p * 0.4), h * 0.1, h * 0.8, '#fff3b8', 0.5);
      for (let L = 0; L < 4; L++) { const col = ['#9ab798', '#6d957b', '#3f6c59', '#173a34'][L]; for (let i = 0; i < 12 - L * 2; i++) { const x = ((rnd(i * 7 + L) + i / (12 - L * 2) - p * (0.2 + L * 0.5) + 5) % 1.2 - 0.1) * w, tw = h * (0.012 + L * 0.018); c.fillStyle = col; c.fillRect(x, 0, tw, h); if (L > 1) for (let k = 0; k < 4; k++) poly(c, [[x + tw / 2, h * (0.02 + k * 0.17)], [x - h * 0.12, h * (0.16 + k * 0.17)], [x + tw + h * 0.12, h * (0.16 + k * 0.17)]], col); } c.fillStyle = 'rgba(235,242,214,.13)'; c.fillRect(0, h * (0.35 + L * 0.12), w, h); }
      hills(c, w, h, 0.93, 0.03, 5, '#0f2a26'); const x = w * (0.12 + p * 0.7), y = h * 0.9 + Math.sin(s * 5) * h * 0.004; c.fillStyle = '#c8622c'; c.beginPath(); c.ellipse(x, y - h * 0.09, h * 0.085, h * 0.045, 0, 0, 7); c.fill(); c.beginPath(); c.ellipse(x + h * 0.09, y - h * 0.14, h * 0.035, h * 0.028, 0, 0, 7); c.fill(); c.fillRect(x - h * 0.06, y - h * 0.07, h * 0.014, h * 0.07); c.fillRect(x + h * 0.045, y - h * 0.07, h * 0.014, h * 0.07); poly(c, [[x + h * 0.075, y - h * 0.16], [x + h * 0.08, y - h * 0.2], [x + h * 0.097, y - h * 0.165]], '#c8622c');
    },
    train(c, w, h, p, s) {
      sky(c, w, h, mix('#1c4e63', '#132038', p), mix('#a9d1cf', '#6f5a86', p), 0.8); hills(c, w, h, 0.55, 0.1, 2.2, mix('#6fa3a0', '#3d3c62', p), p * 2); hills(c, w, h, 0.68, 0.08, 6, mix('#38706f', '#252a4a', p), p * 5);
      c.fillStyle = mix('#1f4b54', '#141a34', p); c.fillRect(0, h * 0.78, w, h * 0.22); c.fillStyle = '#d9d2c4'; c.fillRect(0, h * 0.6, w, h * 0.045);
      for (let i = 0; i < 6; i++) { const x = ((i / 5 - p * 8) % 1.2 + 1.2) % 1.2 * w - w * 0.1; c.fillStyle = '#c3bbab'; c.fillRect(x, h * 0.64, h * 0.05, h * 0.3); }
      const len = w * 0.72, x0 = w * 0.1 + Math.sin(s * 0.5) * w * 0.02; for (let k = 0; k < 3; k++) { const x = x0 + (k * len) / 3; c.fillStyle = '#1d5fa8'; c.beginPath(); c.roundRect(x, h * 0.42, len / 3 - w * 0.008, h * 0.17, k === 2 ? [h * 0.02, h * 0.11, h * 0.02, h * 0.02] : h * 0.02); c.fill(); c.fillStyle = '#f0c24a'; c.fillRect(x, h * 0.535, len / 3 - w * 0.008, h * 0.016); for (let i = 0; i < 5; i++) { c.fillStyle = rnd(i + k * 5) > 0.2 ? '#ffe6a8' : '#8fb6d8'; c.fillRect(x + (len / 3) * (0.08 + i * 0.18), h * 0.45, (len / 3) * 0.12, h * 0.06); } } glow(c, x0 + len, h * 0.54, h * 0.2, '#fff0bf', 0.7);
    },
    news(c, w, h, p, s) {
      sky(c, w, h, '#0d2746', '#174a77'); for (let i = 0; i < 9; i++) { c.fillStyle = `rgba(120,190,240,${0.06 + rnd(i) * 0.12})`; c.fillRect(((rnd(i + 2) + s * 0.01 * (i % 2 ? 1 : -1) + 2) % 1.2 - 0.1) * w, h * rnd(i + 4) * 0.7, w * 0.22, h * 0.09); }
      c.fillStyle = '#0a1a2e'; c.fillRect(w * 0.06, h * 0.12, w * 0.38, h * 0.42); c.save(); c.beginPath(); c.rect(w * 0.07, h * 0.135, w * 0.36, h * 0.39); c.clip(); c.translate(w * 0.07, h * 0.135); S.harbour(c, w * 0.36, h * 0.39, (p * 6) % 1, s); c.restore();
      person(c, w * 0.66, h * 0.8, h * 0.13, '#7b2140', '#b97f5a'); c.fillStyle = '#eee'; poly(c, [[w * 0.66 - h * 0.05, h * 0.55], [w * 0.66 + h * 0.05, h * 0.55], [w * 0.66, h * 0.68]], '#f0ece6'); poly(c, [[w * 0.3, h * 0.76], [w, h * 0.74], [w, h], [w * 0.24, h]], '#dfe6ec'); poly(c, [[w * 0.24, h], [w * 0.285, h * 0.8], [w, h * 0.785], [w, h * 0.83], [w * 0.27, h * 0.85]], '#c23a2b');
      c.fillStyle = '#c23a2b'; c.fillRect(0, h * 0.86, w * 0.16, h * 0.09); c.fillStyle = '#fff'; c.fillRect(w * 0.16, h * 0.86, w * 0.7, h * 0.09); c.fillStyle = '#26323d'; for (let i = 0; i < 9; i++) c.fillRect(((i * 0.09 - s * 0.03 + 9) % 0.7 + 0.17) * w, h * 0.89, w * (0.03 + rnd(i) * 0.035), h * 0.03);
    },
    pitch(c, w, h, p, s) {
      for (let i = 0; i < 9; i++) { c.fillStyle = i % 2 ? '#2f8a45' : '#38994e'; c.fillRect((w / 9) * i, 0, w / 9 + 1, h); } c.fillStyle = '#26324a'; c.fillRect(0, 0, w, h * 0.17); for (let i = 0; i < 150; i++) { c.fillStyle = ['#e7c65a', '#d9dde2', '#c65335', '#5a7fb8'][i % 4]; c.globalAlpha = 0.75; c.fillRect(rnd(i) * w, rnd(i + 200) * h * 0.15, h * 0.014, h * 0.018); } c.globalAlpha = 1;
      c.strokeStyle = 'rgba(255,255,255,.8)'; c.lineWidth = h * 0.008; c.beginPath(); c.moveTo(w * 0.5, h * 0.17); c.lineTo(w * 0.5, h); c.stroke(); c.beginPath(); c.ellipse(w * 0.5, h * 0.58, h * 0.22, h * 0.15, 0, 0, 7); c.stroke(); c.strokeRect(-w * 0.02, h * 0.34, w * 0.17, h * 0.48); c.strokeRect(w * 0.85, h * 0.34, w * 0.17, h * 0.48);
      const t = s * 0.5 + p * 60; for (let i = 0; i < 14; i++) { const x = w * (0.14 + 0.72 * rnd(i) + 0.05 * Math.sin(t + i)), y = h * (0.3 + 0.6 * rnd(i + 30) + 0.04 * Math.cos(t * 1.2 + i)), col = i % 2 ? '#f1f1f1' : '#d43f2c'; c.fillStyle = 'rgba(0,0,0,.25)'; c.beginPath(); c.ellipse(x, y + h * 0.035, h * 0.026, h * 0.009, 0, 0, 7); c.fill(); c.fillStyle = col; c.fillRect(x - h * 0.014, y - h * 0.02, h * 0.028, h * 0.035); c.fillStyle = '#2a1c16'; c.beginPath(); c.arc(x, y - h * 0.032, h * 0.013, 0, 7); c.fill(); c.fillStyle = '#222b3a'; c.fillRect(x - h * 0.012, y + h * 0.013, h * 0.024, h * 0.018); }
      c.fillStyle = '#fff'; c.beginPath(); c.arc(w * (0.5 + 0.3 * Math.sin(t * 0.7)), h * (0.58 + 0.2 * Math.cos(t * 0.9)), h * 0.011, 0, 7); c.fill(); c.fillStyle = 'rgba(12,18,30,.85)'; c.fillRect(w * 0.04, h * 0.05, w * 0.26, h * 0.075); c.fillStyle = '#d43f2c'; c.fillRect(w * 0.04, h * 0.05, w * 0.012, h * 0.075); c.fillStyle = '#fff'; c.font = `700 ${h * 0.05}px Inter,sans-serif`; c.fillText(`RED 1  WHT 1`, w * 0.065, h * 0.105);
    },
    planet(c, w, h, p, s) {
      sky(c, w, h, '#0a0b1a', '#141129'); for (let i = 0; i < 90; i++) { c.globalAlpha = 0.25 + rnd(i) * 0.7; c.fillStyle = '#fff'; const z = h * (0.003 + rnd(i + 8) * 0.006); c.fillRect(((rnd(i + 1) - p * 0.3 * rnd(i + 3) + 1) % 1) * w, rnd(i + 2) * h, z, z); } c.globalAlpha = 1;
      const x = w * (0.68 - p * 0.3), y = h * 0.62, r = h * (0.32 + p * 0.22); glow(c, x, y, r * 1.6, '#d2663b', 0.35); c.save(); c.beginPath(); c.arc(x, y, r, 0, 7); c.clip(); const g = c.createLinearGradient(x - r, y - r, x + r, y + r); g.addColorStop(0, '#f0b27a'); g.addColorStop(0.5, '#b5523a'); g.addColorStop(1, '#2a1230'); c.fillStyle = g; c.fillRect(x - r, y - r, r * 2, r * 2); for (let i = 0; i < 7; i++) { c.globalAlpha = 0.25; c.fillStyle = i % 2 ? '#6d2a30' : '#f6cf9d'; c.beginPath(); c.ellipse(x + Math.sin(i + p * 9) * r * 0.2, y - r + r * 0.3 * i, r * 1.1, r * 0.05, -0.18, 0, 7); c.fill(); } c.restore(); c.globalAlpha = 1;
      const a = p * 5 + s * 0.05, sx = x + Math.cos(a) * r * 1.5, sy = y + Math.sin(a) * r * 0.5; c.fillStyle = '#d9dde2'; c.beginPath(); c.arc(sx, sy, h * 0.03, 0, 7); c.fill();
    },
    kitchen(c, w, h, p, s) {
      c.fillStyle = '#d9b98c'; c.fillRect(0, 0, w, h); for (let y = 0; y < 5; y++) for (let x = 0; x < 9; x++) { c.fillStyle = (x + y) % 2 ? '#e7d1ac' : '#dcc096'; c.fillRect((w / 9) * x + 1, h * 0.12 * y + 1, w / 9 - 2, h * 0.12 - 2); } c.fillStyle = '#6a3a22'; c.fillRect(0, h * 0.12, w, h * 0.03); for (let i = 0; i < 7; i++) { c.fillStyle = ['#b7472a', '#e0a52f', '#6e8b3d', '#8d3b52'][i % 4]; c.beginPath(); c.roundRect(w * (0.06 + i * 0.13), h * 0.035, h * 0.075, h * 0.085, h * 0.01); c.fill(); }
      person(c, w * 0.3, h * 0.78, h * 0.13, '#f2efe8', '#8d5a3b'); c.fillStyle = '#3d2a20'; c.fillRect(0, h * 0.76, w, h * 0.24); c.fillStyle = '#57606a'; c.beginPath(); c.roundRect(w * 0.52, h * 0.52, h * 0.5, h * 0.25, [0, 0, h * 0.06, h * 0.06]); c.fill(); c.fillStyle = mix('#e8b23a', '#a8381f', p); c.beginPath(); c.ellipse(w * 0.52 + h * 0.25, h * 0.52, h * 0.25, h * 0.05, 0, 0, 7); c.fill(); for (let i = 0; i < 5; i++) { const k = (s * 0.25 + i / 5) % 1; c.globalAlpha = 0.35 * (1 - k); c.fillStyle = '#fff'; c.beginPath(); c.arc(w * 0.52 + h * (0.12 + i * 0.07) + Math.sin(s + i) * h * 0.02, h * (0.48 - k * 0.4), h * (0.03 + k * 0.06), 0, 7); c.fill(); } c.globalAlpha = 1;
    },
  };
  const covers = { c1: ['#d8572a', '#f1c164', '#3a1f33'], c2: ['#1f6f78', '#e8d9b8', '#12343b'], c3: ['#8d3560', '#f39a5b', '#2a1530'], c4: ['#3d5a3a', '#d9c06a', '#182a1f'], c5: ['#2d4a86', '#e6e1d6', '#141d3b'], c6: ['#b98a2e', '#3a2a1c', '#f0e0bb'] };
  for (const [k, [a, b, d]] of Object.entries(covers)) S[k] = (c, w, h) => { const n = +k[1]; c.fillStyle = a; c.fillRect(0, 0, w, h); c.fillStyle = d; if (n % 3 === 1) { for (let i = 0; i < 6; i++) { c.beginPath(); c.arc(w * 0.72, h * 0.75, h * (0.72 - i * 0.12), 0, 7); c.fillStyle = i % 2 ? a : d; c.fill(); } c.fillStyle = b; c.beginPath(); c.arc(w * 0.72, h * 0.75, h * 0.1, 0, 7); c.fill(); } else if (n % 3 === 2) { for (let i = 0; i < 7; i++) { c.fillStyle = i % 2 ? b : d; c.fillRect((w / 7) * i, h * (0.15 + 0.5 * Math.abs(Math.sin(i * 1.3 + n))), w / 7 - w * 0.015, h); } } else { poly(c, [[0, h], [w, h * 0.1], [w, h]], d); poly(c, [[0, h * 0.7], [w * 0.7, 0], [w * 0.9, 0], [0, h * 0.95]], b); } };
  return { draw(c, id, w, h, p = 0.3, s = 0) { c.save(); c.globalAlpha = 1; (S[id] || S.harbour)(c, w, h, p, s); c.restore(); } };
})();
