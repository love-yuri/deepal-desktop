import { spawn } from 'node:child_process';
import { mkdir, mkdtemp, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';
import { once } from 'node:events';
import { setTimeout as delay } from 'node:timers/promises';

/** 从设计页提取单独的矢量图标和原始 WebP 图片。 */
async function extract() {
  const result = {};
  const canvas = document.createElement('canvas');
  const context = canvas.getContext('2d');
  const render = async (name, source) => {
    const image = new Image();
    image.src = source;
    await image.decode();
    canvas.width = image.width;
    canvas.height = image.height;
    context.drawImage(image, 0, 0);
    if (name === 'mountains') {
      const mask = context.createLinearGradient(0, 0, 0, image.height);
      for (const [position, color] of [[0, 'transparent'], [.42, 'black'], [.67, 'black'], [.99, 'transparent']]) {
        mask.addColorStop(position, color);
      }
      context.globalCompositeOperation = 'destination-in';
      context.fillStyle = mask;
      context.fillRect(0, 0, image.width, image.height);
    }
    result[name] = canvas.toDataURL().split(',')[1];
  };
  for (const name of ['profile', 'jasmine', 'yeh', 'l06', 'mountains']) {
    await render(name, `assets/${name}.webp`);
  }
  for (const name of ['cabin', 'airflow', 'home-factory', 'home-deepal', 'home-generic']) {
    await render(name, `assets/${name}.svg`);
  }
  for (const [mode, halo, base] of [['light', '#f7fbff', '#e5ebf3'], ['dark', '#202935', '#121720']]) {
    canvas.width = 256;
    canvas.height = 130;
    context.scale(256, 130);
    const gradient = context.createRadialGradient(.4, .05, 0, .4, .05, .86);
    gradient.addColorStop(0, halo);
    gradient.addColorStop(1, base);
    context.fillStyle = gradient;
    context.fillRect(0, 0, 1, 1);
    result[`halo-${mode}`] = canvas.toDataURL().split(',')[1];
  }
  canvas.width = canvas.height = 540;
  context.shadowColor = '#12222044';
  context.shadowBlur = 42;
  context.shadowOffsetY = 15;
  context.beginPath();
  context.roundRect(52, 52, 436, 436, 32);
  context.fill();
  context.globalCompositeOperation = 'destination-out';
  context.shadowColor = 'transparent';
  context.fill();
  result['cover-shadow'] = canvas.toDataURL().split(',')[1];
  const colors = getComputedStyle(document.documentElement);
  const token = name => colors.getPropertyValue(`--${name}`).trim();
  const backgrounds = { performance: 'performance', phoneApp: 'phone', mapApp: 'white', musicApp: 'white' };
  const marker = document.querySelector('.position path').getAttribute('d');
  const originals = { ...glyphs, heartFilled: glyphs.heart, seatRight: glyphs.seat, cameraDark: glyphs.camera,
    compassDark: glyphs.compass, pointer: `<path class="solid" transform="rotate(-12 12 12) scale(.25)" d="${marker}"/>` };
  for (const [name, content] of Object.entries(originals)) {
    const color = { camera: token('label'), compass: token('label'), cameraDark: '#f4f7ff', compassDark: '#f4f7ff', sun: token('sun'), profile: token('wheel-dark') }[name] || '#fff';
    const mirror = ['right', 'next', 'seatRight'].includes(name);
    const transform = mirror ? 'translate(24 0) scale(-1 1)' : name.startsWith('compass') ? 'rotate(22 12 12)' : '';
    const width = ['trunk', 'window', 'plug', 'mirror'].includes(name) ? 1.55 :
      ['camera', 'lamps', 'wifi', 'bell', 'sun', 'seat', 'seatRight', 'defrost', 'rearDefrost', 'volume', 'driveAssist'].includes(name) ? 2 : 1.75;
    const bg = backgrounds[name];
    // 页面按日间配色求值；相机和指南针的夜间变体里，.red 要改用深色主题的 --favorite。
    const red = name.endsWith('Dark') ? '#ff7187' : token('favorite');
    const rect = bg ? `<rect width="24" height="24" fill="${bg === 'white' ? 'white' : 'url(#bg)'}" stroke="none"/>` : '';
    const svg = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" width="192" height="192" color="${color}" fill="${name === 'heartFilled' ? 'white' : 'none'}" stroke="currentColor" stroke-width="${width}" stroke-linecap="round" stroke-linejoin="round">
      <style>.solid{fill:currentColor;stroke:none}.red{fill:${red};stroke:none}.paper{fill:white;stroke:none}.musicGold{fill:${token('music-gold')};stroke:none}.musicGreen{fill:${token('music-green')};stroke:none}.mapGreen{fill:${token('map-icon-green')};stroke:none}.mapGold{fill:${token('map-icon-gold')};stroke:none}.mapBlue{fill:${token('map-icon-blue')};stroke:white;stroke-width:1}</style>
      <defs><clipPath id="clip"><rect width="24" height="24" rx="6.5"/></clipPath><linearGradient id="bg" x2="0%" y2="100%"><stop stop-color="${token(bg + '-light')}"/><stop offset="1" stop-color="${token(bg + '-dark')}"/></linearGradient></defs>
      <g ${bg ? 'clip-path="url(#clip)"' : ''} transform="${transform}">${rect}${content}</g></svg>`;
    await render(`icons/${name}`, `data:image/svg+xml;charset=utf-8,${encodeURIComponent(svg)}`);
  }
  return result;
}

const directory = await mkdtemp(join(tmpdir(), 'deepal-assets-'));
const chrome = spawn(process.env.CHROME || 'C:/Program Files/Google/Chrome/Application/chrome.exe', [
  '--headless', '--no-first-run', '--disable-extensions', '--remote-debugging-port=0', '--allow-file-access-from-files',
  `--user-data-dir=${directory}`, pathToFileURL(join(process.cwd(), 'design/index.html')).href
], { windowsHide: true });
try {
  const port = await new Promise((resolve, reject) => {
    const timeout = setTimeout(() => reject(Error('Chrome startup timeout')), 15000);
    chrome.stderr.on('data', data => {
      const match = String(data).match(/DevTools listening on ws:\/\/127\.0\.0\.1:(\d+)/);
      if (match) { clearTimeout(timeout); resolve(match[1]); }
    });
  });
  await delay(800);
  const pages = await (await fetch(`http://127.0.0.1:${port}/json/list`)).json();
  const socket = new WebSocket(pages.find(page => page.url.endsWith('/design/index.html')).webSocketDebuggerUrl);
  await once(socket, 'open');
  socket.send(JSON.stringify({ id: 1, method: 'Runtime.evaluate', params: {
    expression: `(${extract})()`, returnByValue: true, awaitPromise: true
  }}));
  const [message] = await once(socket, 'message', {signal: AbortSignal.timeout(30000)});
  const {result} = JSON.parse(message.data);
  socket.close();
  if (result.exceptionDetails) throw Error(result.result.description);
  await mkdir('resources/icons', {recursive: true});
  for (const [name, bytes] of Object.entries(result.result.value)) {
    await writeFile(`resources/${name}.png`, Buffer.from(bytes, 'base64'));
  }
} finally {
  chrome.kill();
}
