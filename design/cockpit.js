const find = selector => document.querySelector(selector);
const cockpit = find('#cockpit');
const sheet = find('dialog');
const toast = find('#toast');
let hideToast;

function fitScreen() {
  const style = getComputedStyle(cockpit);
  const width = parseFloat(style.getPropertyValue('--width'));
  const height = parseFloat(style.getPropertyValue('--height'));
  const viewport = document.documentElement;
  cockpit.style.zoom = Math.min(viewport.clientWidth / width, viewport.clientHeight / height);
}

fitScreen();
window.addEventListener('resize', fitScreen);

function notify(message) {
  clearTimeout(hideToast);
  toast.textContent = message;
  hideToast = setTimeout(() => { toast.textContent = ''; }, 1800);
}

function toggle(button) {
  const pressed = button.ariaPressed !== 'true';
  button.ariaPressed = String(pressed);
  return pressed;
}

document.querySelectorAll('[data-toggle]').forEach(button => {
  button.onclick = () => {
    const active = toggle(button);
    const name = button.dataset.toggle;
    const state = name === '后视镜' ? (active ? '折叠' : '展开') : (active ? '开启' : '关闭');
    notify(`${name}已${state}`);
  };
});

const temperatures = Array.from(document.querySelectorAll('.degrees'));
const settings = { driver: 23.5, passenger: 23.5, fan: 3, volume: 35 };

function updateClimate() {
  temperatures[0].textContent = settings.driver.toFixed(1) + '°';
  temperatures[1].textContent = settings.passenger.toFixed(1) + '°';
  temperatures.forEach(button => { button.ariaLabel = button.ariaLabel.slice(0, 4) + button.textContent; });
}

document.querySelectorAll('[data-temp]').forEach(button => {
  button.onclick = () => {
    const zone = button.closest('.passenger') ? 'passenger' : 'driver';
    settings[zone] = Math.min(32, Math.max(16, settings[zone] + Number(button.dataset.temp)));
    updateClimate();
  };
});
updateClimate();

// 离线预览用整条路线的位置演示路况，Android 使用高德回传的剩余分段。
const previewRoad = [[.47, 'open'], [.53, 'slow'], [.59, 'jam'], [.63, 'heavy'], [.68, 'slow'], [1, 'open']];
const routeStrip = find('.route-progress');
let roadStart = 0;
for (const [end, state] of previewRoad) {
  const segment = document.createElement('div');
  segment.style.cssText = `flex:${end - roadStart};background:var(--${state})`;
  find('.route-road').append(segment);
  roadStart = end;
}
function showRouteProgress(progress) {
  const current = previewRoad.find(([end]) => end > progress);
  routeStrip.style.setProperty('--driven', progress * 100 + '%');
  routeStrip.setAttribute('aria-valuenow', Math.round(progress * 100));
  find('.eta').style.setProperty('--current-road', current ? `var(--${current[1]})` : 'inherit');
}
showRouteProgress(.24);

const overview = find('#overview');
function showOverview(active) {
  find('.navigation').classList.toggle('overview', active);
  overview.ariaPressed = String(active);
  overview.ariaLabel = active ? '继续导航' : '全览路线';
  paintIcon(overview.querySelector('i'), active ? 'locate' : 'overview');
}

function navigating(active) {
  find('.navigation').classList.remove('located');
  find('.navigation').classList.toggle('inactive', !active);
  find('#resume').hidden = active;
  showOverview(false);
  notify(active ? '开始导航至杭州东站' : '导航已结束');
}

overview.onclick = () => showOverview(overview.ariaPressed !== 'true');
find('#end').onclick = () => navigating(false);
find('#resume').onclick = () => navigating(true);

const songs = [
  { name: '七里香', cover: 'jasmine', seconds: 299 },
  { name: '晴天', cover: 'yeh', seconds: 269 },
  { name: '搁浅', cover: 'jasmine', seconds: 239 },
  { name: '她的睫毛', cover: 'yeh', seconds: 232 }
];
let current = 0;
let playing = true;
let shuffle = false;
const progress = find('#progress');
const favorite = find('#favorite');

function clock(seconds) {
  return [Math.floor(seconds / 60), seconds % 60].map(value => String(value).padStart(2, '0')).join(':');
}

function fillBar(input) {
  const percent = (input.value - input.min) / (input.max - input.min) * 100;
  input.style.setProperty('--played', `${percent}%`);
}

function updateTime() {
  find('#elapsed').textContent = clock(progress.valueAsNumber);
  fillBar(progress);
}

function setPlaying(active) {
  playing = active;
  paintIcon(find('#play i'), active ? 'pause' : 'play');
  find('#play').ariaLabel = active ? '暂停' : '播放';
}

function selectSong(index) {
  current = (index + songs.length) % songs.length;
  const song = songs[current];
  find('#cover').src = `assets/${song.cover}.webp`;
  find('#cover').alt = `${song.name}专辑封面`;
  find('#title').textContent = song.name;
  find('#duration').textContent = clock(song.seconds);
  favorite.ariaPressed = String(Boolean(song.liked));
  progress.max = song.seconds;
  progress.value = 0;
  updateTime();
  setPlaying(true);
}

function nextSong() {
  const skip = shuffle ? Math.floor(Math.random() * (songs.length - 1)) + 1 : 1;
  selectSong(current + skip);
}

find('#mode').onclick = event => {
  shuffle = !shuffle;
  paintIcon(find('#mode i'), shuffle ? 'shuffle' : 'repeat');
  event.currentTarget.ariaLabel = shuffle ? '随机播放' : '列表循环';
  notify(event.currentTarget.ariaLabel);
};
favorite.onclick = () => { songs[current].liked = toggle(favorite); };
find('#play').onclick = () => setPlaying(!playing);
find('#prev').onclick = () => selectSong(current - 1);
find('#next').onclick = nextSong;
progress.oninput = updateTime;
updateTime();
setInterval(() => {
  if (!playing || progress.matches(':active')) return;
  progress.valueAsNumber++;
  if (progress.value === progress.max) nextSong();
  else updateTime();
}, 1000);

const titles = {
  notifications: '通知', profile: '驾驶员资料', vehicle: '车辆控制', navigation: '杭州东站',
  queue: '播放队列', climate: '双区空调', volume: '媒体音量', phone: '蓝牙电话', apps: '全部应用',
  settings: '设置', wifi: 'Wi-Fi', mapSettings: '高德地图设置', mapLogout: '退出手机高德账号？'
};
const body = find('#sheetBody');
const mainView = find('main');
const settingsLayer = find('#settingsLayer');
const settingsPage = find('#settingsPage');
const settingsDropBody = find('#settingsDropBody');
const settingsDropTail = find('#settingsDropTail');
const settingsDropPath = find('#settingsDropTailPath');
const settingsScrim = find('#settingsScrim');
const settingsButton = find("[data-open='settings']");
const settingsButtonIcon = settingsButton.querySelector('i');
const reduceMotion = matchMedia('(prefers-reduced-motion: reduce)');

const settingsClamp = value => Math.min(1, Math.max(0, value));
const settingsSmooth = value => {
  const t = settingsClamp(value);
  return t * t * (3 - 2 * t);
};
const settingsRange = (start, end, progress) => settingsSmooth((progress - start) / (end - start));
const settingsMix = (from, to, t) => from + (to - from) * t;

let settingsOpen = false;
let settingsProgress = 0;
let settingsFrame = 0;
let settingsGeometry = null;

function settingsGeometryNow() {
  const style = getComputedStyle(cockpit);
  const width = parseFloat(style.getPropertyValue('--width'));
  const height = parseFloat(style.getPropertyValue('--height'));
  const status = parseFloat(style.getPropertyValue('--status'));
  const dock = parseFloat(style.getPropertyValue('--dock'));
  const cockpitBounds = cockpit.getBoundingClientRect();
  const scale = cockpitBounds.width / width;
  const iconBounds = settingsButtonIcon.getBoundingClientRect();
  const centerX = (iconBounds.left + iconBounds.width / 2 - cockpitBounds.left) / scale;
  const centerY = (iconBounds.top + iconBounds.height / 2 - cockpitBounds.top) / scale;
  settingsDropTail.setAttribute('viewBox', `0 0 ${width} ${height}`);
  return {
    icon: { centerX, centerY },
    page: { left: 0, top: status, width, height: height - status - dock },
  };
}

function renderSettings(progress) {
  const p = settingsClamp(progress);
  if (p <= 0 && !settingsOpen) {
    settingsScrim.style.opacity = '0';
    settingsPage.style.opacity = '0';
    settingsDropBody.style.opacity = '0';
    settingsDropTail.style.display = 'none';
    return;
  }
  if (!settingsGeometry) settingsGeometry = settingsGeometryNow();
  const { icon, page } = settingsGeometry;
  const target = { x: page.left + page.width / 2, y: page.top + page.height / 2 };
  const offset = {
    x: (target.x - icon.centerX) * settingsRange(.05, .92, p),
    y: (target.y - icon.centerY) * settingsRange(.05, .92, p),
  };
  const center = { x: icon.centerX + offset.x, y: icon.centerY + offset.y };
  const drop = 24 * settingsRange(0, .12, p) + 56 * settingsRange(.08, .46, p);
  const spread = settingsRange(.3, 1, p);
  const w = settingsMix(2 * drop, page.width, spread);
  const h = settingsMix(2 * drop, page.height, spread);
  const radius = settingsMix(Math.min(w, h) / 2, 0, settingsRange(.4, 1, p));
  const content = settingsRange(.52, .86, p);
  const dim = settingsRange(0, .85, p);
  const reach = Math.hypot(offset.x, offset.y) * (1 - settingsRange(.18, .58, p));

  settingsLayer.hidden = false;
  settingsScrim.style.opacity = String((66 / 255) * dim);
  settingsDropBody.style.opacity = '1';
  settingsDropBody.style.left = `${center.x - w / 2}px`;
  settingsDropBody.style.top = `${center.y - h / 2}px`;
  settingsDropBody.style.width = `${w}px`;
  settingsDropBody.style.height = `${h}px`;
  settingsDropBody.style.borderRadius = `${radius}px`;
  settingsPage.style.opacity = String(content);
  settingsPage.style.transform =
    `translate(${w / 2 - (page.width / 2) * spread}px, ${h / 2 - (page.height / 2) * spread}px) scale(${spread})`;
  settingsPage.style.pointerEvents = settingsOpen && p >= .999 ? 'auto' : 'none';

  if (reach > drop) {
    const tip = Math.min(18, drop * .5, reach - drop);
    const neck = (reach + drop) * .5;
    const path =
      `M0 ${-drop}` +
      `C${-drop} ${-drop} ${-neck} ${-tip} ${-reach} ${-tip}` +
      `C${-reach - 1.33 * tip} ${-tip} ${-reach - 1.33 * tip} ${tip} ${-reach} ${tip}` +
      `C${-neck} ${tip} ${-drop} ${drop} 0 ${drop}Z`;
    settingsDropPath.setAttribute('d', path);
    const angle = Math.atan2(offset.y, offset.x) * 180 / Math.PI;
    settingsDropPath.setAttribute('transform', `translate(${center.x} ${center.y}) rotate(${angle})`);
    settingsDropTail.style.display = '';
  } else {
    settingsDropPath.removeAttribute('d');
    settingsDropTail.style.display = 'none';
  }
}

function finishSettings() {
  if (settingsFrame) cancelAnimationFrame(settingsFrame);
  settingsFrame = 0;
  settingsProgress = 0;
  settingsLayer.hidden = true;
  settingsLayer.inert = true;
  settingsDropBody.style.opacity = '0';
  settingsDropTail.style.display = 'none';
  settingsDropPath.removeAttribute('d');
  settingsPage.style.opacity = '0';
  settingsPage.style.transform = 'scale(1)';
  settingsPage.style.pointerEvents = 'none';
  settingsScrim.style.opacity = '0';
  mainView.inert = false;
  mainView.classList.remove('settings-open');
}

function setSettingsOpen(open) {
  if (open === settingsOpen) return;
  settingsOpen = open;
  mainView.classList.toggle('settings-open', open);
  mainView.inert = true;
  settingsGeometry = settingsGeometryNow();
  const from = settingsProgress;
  const to = open ? 1 : 0;
  if (settingsFrame) cancelAnimationFrame(settingsFrame);
  settingsFrame = 0;
  if (reduceMotion.matches || Math.abs(from - to) < .0001) {
    if (open) {
      settingsProgress = 1;
      renderSettings(1);
      settingsLayer.inert = false;
    } else {
      finishSettings();
    }
    return;
  }
  settingsLayer.hidden = false;
  settingsLayer.inert = false;
  renderSettings(from);
  const started = performance.now();
  const duration = 210 * Math.abs(to - from);
  const tick = now => {
    const t = Math.min(1, (now - started) / duration);
    settingsProgress = settingsMix(from, to, t);
    renderSettings(settingsProgress);
    if (t < 1) {
      settingsFrame = requestAnimationFrame(tick);
      return;
    }
    settingsFrame = 0;
    settingsProgress = to;
    if (open) {
      renderSettings(1);
      settingsLayer.inert = false;
    } else {
      finishSettings();
    }
  };
  settingsFrame = requestAnimationFrame(tick);
}

function syncDesktopSetting(button, enabled) {
  button.ariaPressed = String(enabled);
  button.querySelector('.settings-row-state').textContent = enabled ? '已开启' : '已关闭';
}

function closeSettings() {
  setSettingsOpen(false);
}

function openSettings() {
  sheet.close();
  setSettingsOpen(true);
}

const settingsNav = Array.from(settingsPage.querySelectorAll('.settings-nav[data-settings-category]'));
const settingsPanes = Array.from(settingsPage.querySelectorAll('.settings-pane'));
settingsNav.forEach(button => {
  button.onclick = () => {
    const target = button.dataset.settingsCategory;
    settingsNav.forEach(item => {
      const active = item === button;
      item.classList.toggle('active', active);
      if (active) item.setAttribute('aria-current', 'page');
      else item.removeAttribute('aria-current');
    });
    settingsPanes.forEach(pane => { pane.hidden = pane.dataset.pane !== target; });
  };
});

// 离线预览与原生共用示意图。未知桌面只画通用图标。
function showDesktopChoices(entries, current) {
  const group = find('.settings-choices');
  const note = find('.settings-footnote span');
  const select = name => {
    for (const option of group.children) option.ariaPressed = String(option.dataset.desktop === name);
    note.textContent = entries.some(entry => entry.name === name)
      ? '切换默认桌面后需重启车机生效'
      : '当前默认桌面不可用，切换默认桌面后需重启车机生效';
  };
  group.replaceChildren();
  group.hidden = !entries.length;
  find('.settings-empty').hidden = !!entries.length;
  find('.settings-footnote').hidden = !entries.length;
  for (const { name, title, preview } of entries) {
    const button = find('#desktopChoice').content.firstElementChild.cloneNode(true);
    button.dataset.desktop = name;
    button.querySelector('strong').textContent = title;
    const art = document.createElement('img');
    art.src = `assets/home-${preview || 'generic'}.svg`;
    art.alt = '';
    button.prepend(art);
    button.onclick = () => select(name);
    group.append(button);
  }
  select(current);
}

showDesktopChoices([
  { name: 'com.tinnove.launcher', title: '原厂桌面', preview: 'factory' },
  { name: 'yuri.deepal.desktop', title: '深蓝桌面', preview: 'deepal' }
], 'com.tinnove.launcher');

settingsPage.querySelectorAll('.settings-row[data-setting]').forEach(button => {
  button.onclick = () => syncDesktopSetting(button, button.ariaPressed !== 'true');
});
settingsPage.querySelector('.settings-close').onclick = closeSettings;
settingsPage.querySelector('.settings-exit').onclick = () => window.close();

function action(label, callback) {
  const button = document.createElement('button');
  button.textContent = label;
  button.onclick = () => { sheet.close(); callback(); };
  body.append(button);
}

function slider(label, key, min, max, step, unit) {
  const row = document.createElement('label');
  row.innerHTML = `${label}<span></span><input type='range' min='${min}' max='${max}' step='${step}' value='${settings[key]}'>`;
  const input = row.querySelector('input');
  input.oninput = () => {
    settings[key] = input.valueAsNumber;
    row.querySelector('span').textContent = input.value + unit;
    fillBar(input);
    updateClimate();
  };
  input.oninput();
  body.append(row);
}

function wifiBars(level) {
  const heights = [10, 16, 22, 28];
  return `<span class='wifi-bars'>${heights.map((height, index) =>
    `<i class='${index < level ? '' : 'off'}' style='height:${height}px'></i>`).join('')}</span>`;
}

function wifiSheet() {
  const networks = [
    { ssid: 'DEEPAL-5G', level: 4, caption: 'WPA2 加密 · 已连接', icon: 'lock' },
    { ssid: 'DEEPAL-Guest', level: 3, caption: '开放网络', icon: 'unlock' },
    { ssid: 'HOME-2.4G', level: 3, caption: 'WPA2 加密', icon: 'lock', selected: true },
    { ssid: 'Studio-5G', level: 2, caption: 'WPA3 加密', icon: 'lock' },
    { ssid: 'WeakNet', level: 1, caption: 'WPA2 加密', icon: 'lock' }
  ];
  const rows = networks.map(net => `
    <button class='wifi-row${net.selected ? ' selected' : ''}'>
      ${wifiBars(net.level)}
      <span class='meta'><b>${net.ssid}</b><small>${net.caption}</small></span>
      <i class='wifi-lock' data-icon='${net.icon}'></i>
    </button>`).join('');
  const keys = [
    ['q', 'w', 'e', 'r', 't', 'y', 'u', 'i', 'o', 'p'],
    ['a', 's', 'd', 'f', 'g', 'h', 'j', 'k', 'l']
  ].map(row => `<div class='kb-row'>${row.map(key => `<button>${key}</button>`).join('')}</div>`).join('');
  return `
    <div class='wifi-layout'>
      <div class='wifi-left'>
        <div class='wifi-current-label'>当前连接</div>
        <div class='wifi-card'><i data-icon='wifi'></i><div><b>DEEPAL-5G</b><small>IP 192.168.1.42</small></div></div>
        <div class='wifi-section'><h3>附近网络</h3><button class='wifi-refresh'>刷新列表</button></div>
        <div class='wifi-list'>${rows}</div>
      </div>
      <div class='wifi-detail'>
        <div class='wifi-detail-head'><h3>HOME-2.4G</h3><p>WPA2 加密</p></div>
        <div class='wifi-password'><span>••••••••</span><button>显示</button></div>
        <div class='wifi-feedback'></div>
        <div class='wifi-keyboard'>
          ${keys}
          <div class='kb-row'>
            <button class='wide'>大写</button><button>z</button><button>x</button><button>c</button>
            <button>v</button><button>b</button><button>n</button><button>m</button><button class='wide'>删除</button>
          </div>
          <div class='kb-row'><button class='xwide'>符号</button><button class='space'>空格</button></div>
        </div>
        <div class='wifi-actions'><button class='wifi-cancel'>取消</button><button class='wifi-connect'>连接</button></div>
      </div>
    </div>`;
}

function mapSettingsSheet() {
  // 仅用独立的设计稿入口检查已登录布局，离线原型不维护账号数据。
  const signedIn = location.hash === '#map-settings-signed-in';
  const groups = [
    [
      signedIn ? ['handset', '手机高德账号', '已登录'] : ['handset', '手机高德地图登录', '收藏与历史记录'],
      ['headUnit', '车机高德登录', '接收手机发送的地点'],
    ],
    [
      ['plate', '车牌设置', '添加或管理车辆'],
      ['shirt', '皮肤设置', '地图主题与车标'],
      ['waveform', '语音设置', '导航语音包'],
      ['mapLayers', '地图设置', '地图模式与显示内容'],
    ],
  ];
  for (const rows of groups) {
    const group = document.createElement('div');
    group.className = 'map-options';
    for (const [symbol, title, detail] of rows) {
      const button = document.createElement('button');
      button.innerHTML = `<i data-icon='${symbol}'></i><span>${title}</span><small>${detail}</small><i data-icon='right'></i>`;
      button.querySelectorAll('i').forEach(icon => paintIcon(icon, icon.dataset.icon));
      button.onclick = () => {
        sheet.close();
        notify(`${title}暂不可用`);
      };
      if (symbol === 'handset' && signedIn) {
        const row = document.createElement('div');
        row.className = 'mobile-account';
        const logout = document.createElement('button');
        logout.textContent = '退出登录';
        logout.className = 'map-sign-out';
        logout.setAttribute('aria-label', '退出手机高德登录');
        logout.onclick = () => openSheet('mapLogout');
        row.append(button, logout);
        group.append(row);
      } else {
        group.append(button);
      }
    }
    body.append(group);
  }
}

function mapLogoutSheet() {
  body.innerHTML = `<p class="map-logout-message">再次查看部分地点详情时，可能需要重新登录。<br>车机高德账号不受影响。</p>
    <div class="map-logout-actions"><button>取消</button><button class="map-sign-out">退出登录</button></div>`;
  find('.map-logout-actions button').onclick = () => openSheet('mapSettings');
  find('.map-logout-actions .map-sign-out').onclick = () => {
    sheet.close();
    notify('退出登录暂不可用');
  };
}

function openSheet(name) {
  if (name === 'settings') {
    if (settingsOpen) closeSettings();
    else openSettings();
    return;
  }
  closeSettings();
  find('#sheetTitle').textContent = titles[name];
  body.replaceChildren();
  sheet.dataset.sheet = name;
  switch (name) {
    case 'mapSettings': mapSettingsSheet(); break;
    case 'mapLogout': mapLogoutSheet(); break;
    case 'climate':
      slider('主驾', 'driver', 16, 32, .5, '°C');
      slider('副驾', 'passenger', 16, 32, .5, '°C');
      slider('风量', 'fan', 0, 8, 1, ' 档');
      break;
    case 'volume':
      slider('音量', 'volume', 0, 100, 1, '%');
      break;
    case 'vehicle':
      find('.garage').querySelectorAll('[aria-pressed]').forEach(button => {
        const pressed = button.ariaPressed === 'true';
        const label = button.dataset.toggle === '后视镜' ? (pressed ? '展开后视镜' : '折叠后视镜') :
          (pressed ? '关闭' : '打开') + button.dataset.toggle;
        action(label, () => button.click());
      });
      break;
    case 'queue':
      songs.forEach((song, index) => action(`${index === current ? '当前 · ' : ''}${song.name}　${clock(song.seconds)}`, () => selectSong(index)));
      break;
    case 'navigation': {
      const active = find('#resume').hidden;
      body.textContent = '经新业路、庆春东路 · 9.6 公里 · 18 分钟';
      action(active ? '结束导航' : '开始导航', () => navigating(!active));
      break;
    }
    case 'apps':
      ['vehicle', 'navigation', 'queue', 'phone', 'climate'].forEach(key => action(titles[key], () => openSheet(key)));
      break;
    case 'notifications': body.textContent = '暂无新通知'; break;
    case 'profile': body.textContent = '深蓝 L06 · 车主模式'; break;
    case 'phone': body.textContent = '未连接手机，请先在车机系统中配对蓝牙。'; break;
    case 'wifi':
      body.innerHTML = wifiSheet();
      body.querySelectorAll('[data-icon]').forEach(element => paintIcon(element, element.dataset.icon));
      break;
  }
  sheet.showModal();
}

// 离线原型没有原生窗口的测量数据，仅预览布局和拖动。
const monitor = find('#monitor');
const monitorButton = find('#performanceButton');
function showMonitor(open) {
  monitor.hidden = !open;
  monitorButton.setAttribute('aria-expanded', String(open));
}
monitorButton.onclick = () => showMonitor(monitor.hidden);
monitor.querySelector('button').onclick = () => showMonitor(false);
window.addEventListener('keydown', event => {
  if (event.key !== 'Escape') return;
  if (settingsOpen) closeSettings();
  else if (!sheet.open) showMonitor(false);
});
monitor.onpointerdown = event => {
  if (!event.isPrimary || event.button !== 0 || event.target.closest('button')) return;
  const scale = cockpit.getBoundingClientRect().width / cockpit.offsetWidth;
  const left = monitor.offsetLeft - event.clientX / scale;
  const top = monitor.offsetTop - event.clientY / scale;
  const minY = find('header').offsetHeight;
  const maxY = find('footer').offsetTop - monitor.offsetHeight;
  monitor.setPointerCapture(event.pointerId);
  monitor.onpointermove = move => {
    if (!monitor.hasPointerCapture(move.pointerId)) return;
    const x = Math.min(cockpit.offsetWidth - monitor.offsetWidth, Math.max(0, left + move.clientX / scale));
    const y = Math.min(maxY, Math.max(minY, top + move.clientY / scale));
    monitor.style.left = x + 'px';
    monitor.style.top = y + 'px';
  };
};
monitor.onlostpointercapture = () => { monitor.onpointermove = null; };

document.querySelectorAll('[data-open]').forEach(button => {
  button.onclick = () => openSheet(button.dataset.open);
});
if (location.hash === '#settings') {
  openSettings();
} else if (['#map-home', '#map-settings', '#map-settings-signed-in'].includes(location.hash)) {
  navigating(false);
  notify('');
  if (location.hash !== '#map-home') openSheet('mapSettings');
}
find('#close').onclick = () => sheet.close();
sheet.onclick = event => {
  if (event.target !== sheet) return;
  const bounds = sheet.getBoundingClientRect();
  if (event.clientX < bounds.left || event.clientX > bounds.right ||
      event.clientY < bounds.top || event.clientY > bounds.bottom) sheet.close();
};
