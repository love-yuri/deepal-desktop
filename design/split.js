const desktop = find('main');
const splitters = Array.from(desktop.querySelectorAll('.splitter'));
const hint = find('#splitHint');
const mapPanel = find('main .navigation');
let coveredTransition;
const layoutStyle = getComputedStyle(desktop);
const gap = parseFloat(layoutStyle.getPropertyValue('--gap'));
const side = parseFloat(layoutStyle.getPropertyValue('--side'));
const edge = parseFloat(layoutStyle.getPropertyValue('--edge'));
const screenWidth = parseFloat(layoutStyle.getPropertyValue('--width'));
const span = screenWidth - 2 * edge;
const triple = [side, span - 2 * (side + gap), side];
const third = (span - gap) / 3;
const wideLeft = [third * 2, third];
const wideRight = [side, span - side - gap];
let order = Array.from(desktop.querySelectorAll('section'));
let visible = order.slice();
let widths = triple;
let gesture;
let suppressClick = false;

function paintLayout(panels, sizes) {
  const full = panels.length === 1;
  desktop.classList.toggle('edge-transition', full || !!desktop.querySelector('.expanded'));
  for (const panel of order) panel.classList.toggle('expanded', full && panel === panels[0]);
  let left = full ? -edge : 0;
  panels.forEach((panel, index) => {
    panel.style.left = `${left}px`;
    panel.style.width = `${sizes[index]}px`;
    panel.inert = false;
    left += sizes[index] + gap;
    if (index < sizes.length - 1) splitters[index].style.left = `${left - gap / 2}px`;
  });
  for (const panel of order) {
    if (panels.includes(panel)) continue;
    panel.inert = true;
    panel.style.width = '0px';
  }
  splitters.forEach((bar, index) => { bar.hidden = index >= sizes.length - 1; });
}

function sameLayout(panels, sizes) {
  return panels.length === visible.length &&
    panels.every((panel, index) => panel === visible[index] && sizes[index] === widths[index]);
}

function arrange(panels, sizes) {
  if (!sameLayout(panels, sizes) && panels.includes(mapPanel) && mapPanel.classList.contains('inactive')) {
    mapPanel.classList.add('located');
  }
  let index = 0;
  order = order.map(panel => panels.includes(panel) ? panels[index++] : panel);
  visible = panels;
  widths = sizes;
  paintLayout(visible, widths);
}

function coverMap(transition, panels) {
  if (!visible.includes(mapPanel) && !panels.includes(mapPanel)) return;
  coveredTransition = transition;
  mapPanel.classList.add('covered');
}

function selectLayout(panels, sizes) {
  if (sameLayout(panels, sizes)) return;
  const transition = {};
  coverMap(transition, panels);
  arrange(panels, sizes);
  revealMap(transition);
}

function restore() {
  selectLayout(order.slice(), triple);
}

function showLayouts(panel) {
  const key = panel.querySelector('.handle').dataset.panel;
  const neighbor = visible.find(item => item !== panel) || order.find(item => item !== panel);
  find('#sheetTitle').textContent = '分屏布局';
  body.replaceChildren();
  action('三分屏', restore);
  action('2 : 1　当前窗口居左', () => selectLayout([panel, neighbor], wideLeft));
  action('1 : 2　当前窗口居右', () => selectLayout([neighbor, panel], wideRight));
  action('当前窗口全屏', () => selectLayout([panel], [screenWidth]));
  action(titles[key], () => openSheet(key));
  sheet.showModal();
}

function reordered(from, to) {
  const panels = visible.slice();
  panels.splice(to, 0, panels.splice(from, 1)[0]);
  return panels;
}

function snap(index, delta) {
  const divider = widths[index] + (index ? widths[0] + gap : 0) + gap / 2 + delta;
  const left = visible[index];
  const right = visible[index + 1];
  if (divider < span * .08) return [[right], [screenWidth], '全屏'];
  if (divider > span * .92) return [[left], [screenWidth], '全屏'];
  if (visible.length === 2) {
    return divider > span / 2 ? [visible, wideLeft, '2 : 1'] : [visible, wideRight, '1 : 2'];
  }
  if (Math.abs(delta) < 125) return [visible, triple, '三分屏'];
  const hidden = delta < 0 ? left : right;
  const panels = visible.filter(panel => panel !== hidden);
  return index === 0 ? [panels, wideLeft, '2 : 1'] : [panels, wideRight, '1 : 2'];
}

function resizePanels(index, delta) {
  const sizes = widths.slice();
  const grow = delta > 0 ? index : index + 1;
  const step = Math.sign(delta);
  let remaining = Math.abs(delta);
  for (let target = grow + step; remaining > 0 && target >= 0 && target < sizes.length; target += step) {
    const amount = Math.min(sizes[target], remaining);
    sizes[target] -= amount;
    sizes[grow] += amount;
    remaining -= amount;
  }
  paintLayout(visible, sizes);
  hint.textContent = snap(index, delta)[2];
  hint.hidden = false;
}

function dragPanel(state) {
  const {panel, index, delta, centers} = state;
  const center = centers[index] + delta;
  const nearest = centers.reduce((best, point, slot) =>
    Math.abs(point - center) < Math.abs(centers[best] - center) ? slot : best, index);
  if (nearest !== state.target) {
    state.target = nearest;
    paintLayout(reordered(index, nearest), widths);
  }
  panel.style.width = `${widths[index]}px`;
  const left = center - widths[index] / 2;
  panel.style.left = `${Math.max(-90, Math.min(span - widths[index] + 90, left))}px`;
}

desktop.addEventListener('pointerdown', event => {
  if (gesture || !event.isPrimary || event.button !== 0) return;
  suppressClick = false;
  const bar = event.target.closest('.splitter');
  const panel = event.target.closest('section');
  const scale = desktop.getBoundingClientRect().width / span;
  if (!bar) {
    if (!panel || visible.length === 1 || event.target.closest('button:not(.handle), input')) return;
    if (event.clientY - panel.getBoundingClientRect().top > 104 * scale) return;
  }
  const owner = bar || event.target.closest('.handle') || panel;
  const index = bar ? splitters.indexOf(bar) : visible.indexOf(panel);
  let start = 0;
  const centers = widths.map(width => {
    const center = start + width / 2;
    start += width + gap;
    return center;
  });
  owner.setPointerCapture(event.pointerId);
  gesture = { owner, panel, bar, index, target: index, centers, scale, pointer: event.pointerId, start: event.clientX };
});

desktop.addEventListener('pointermove', event => {
  if (!gesture || event.pointerId !== gesture.pointer) return;
  const delta = (event.clientX - gesture.start) / gesture.scale;
  if (!gesture.active) {
    if (Math.abs(delta) < 10) return;
    gesture.active = true;
    coverMap(gesture, visible);
    desktop.classList.add(gesture.bar ? 'resizing' : 'reordering');
    gesture.panel?.classList.remove('settling');
    gesture.panel?.classList.add('moving');
  }
  gesture.delta = delta;
  if (gesture.bar) resizePanels(gesture.index, delta);
  else dragPanel(gesture);
});

// 离线预览的地图随浏览器布局重绘。等换位、宽度吸附和抬起回弹都完成再揭开。
async function revealMap(transition) {
  if (coveredTransition !== transition) return;
  const motion = order.flatMap(panel => panel.getAnimations());
  await Promise.allSettled(motion.map(animation => animation.finished));
  if (coveredTransition !== transition) return;
  coveredTransition = null;
  mapPanel.classList.remove('covered');
}

function finishGesture(commit) {
  if (!gesture) return;
  const state = gesture;
  gesture = null;
  if (state.owner.hasPointerCapture(state.pointer)) state.owner.releasePointerCapture(state.pointer);
  if (!state.active) return;
  suppressClick = true;
  desktop.classList.remove('resizing', 'reordering');
  hint.hidden = true;
  if (state.panel) {
    state.panel.classList.remove('moving');
    if (!matchMedia('(prefers-reduced-motion: reduce)').matches) state.panel.classList.add('settling');
  }
  if (!commit) paintLayout(visible, widths);
  else if (state.bar) arrange(...snap(state.index, state.delta));
  else arrange(reordered(state.index, state.target), widths);
  revealMap(state);
}

for (const type of ['pointerup', 'pointercancel', 'lostpointercapture']) {
  desktop.addEventListener(type, event => {
    if (event.pointerId === gesture?.pointer) finishGesture(type === 'pointerup');
  });
}
desktop.addEventListener('click', event => {
  if (suppressClick && event.detail) {
    event.stopImmediatePropagation();
    event.preventDefault();
  }
}, true);
window.addEventListener('blur', () => finishGesture(false));
window.addEventListener('resize', () => finishGesture(false));
window.addEventListener('keydown', event => {
  if (event.key === 'Escape') finishGesture(false);
});

for (const panel of order) {
  const handle = panel.querySelector('.handle');
  handle.onclick = () => showLayouts(panel);
  handle.onkeydown = event => {
    const index = visible.indexOf(panel);
    const step = event.key === 'ArrowLeft' ? -1 : event.key === 'ArrowRight' ? 1 : 0;
    if (step && visible[index + step]) selectLayout(reordered(index, index + step), widths);
  };
  panel.addEventListener('animationend', event => {
    if (event.animationName === 'bounce') panel.classList.remove('settling');
  });
}
splitters.forEach((bar, index) => {
  bar.onclick = () => showLayouts(visible[index]);
  bar.onkeydown = event => {
    if (event.key === 'ArrowLeft') selectLayout(...snap(index, -600));
    if (event.key === 'ArrowRight') selectLayout(...snap(index, 600));
  };
});
find('#home').onclick = () => selectLayout([mapPanel], [screenWidth]);
paintLayout(visible, widths);
