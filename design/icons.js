const glyphs = {
  display: `<rect x='2' y='4' width='20' height='14' rx='3'/><path d='M8 21h8M12 18v3'/>`,
  info: `<circle cx='12' cy='12' r='9.5'/><path d='M11 11h1v5m-1 0h2'/><circle class='solid' cx='12' cy='7.5' r='1.15'/>`,
  startup: `<path d='M4 7.5a9 9 0 1 1-1 7M4 3v5h5'/><path class='solid' d='M10 8.5a.6.6 0 0 0-1 .5v6a.6.6 0 0 0 1 .5l5.6-3a.6.6 0 0 0 0-1Z'/>`,
  speed: `<path d='M4.3 18a10 10 0 1 1 15.4 0M5.5 13H7m1-5 1 1m3-3v1.6m5.5 5.4H19M12 15l4-6'/><circle cx='12' cy='15' r='2'/>`,
  power: `<path d='M12 2v10m-5-8a9.5 9.5 0 1 0 10 0'/>`,
  engine: `<path d='M5 9h10a2 2 0 0 1 2 2v2a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-2a2 2 0 0 1 2-2ZM8 9V6h5v3M13 6h3M3 11H1v4h2M9 16v3m5-3v3M17 11h2l2-2v8l-2-2h-2'/>`,
  snowflake: `${[0,60,120,180,240,300].map(angle=>`<path transform='rotate(${angle} 12 12)' d='M12 12V1.5M9 4l3 3 3-3'/>`).join('')}`,
  recirc: `<path d='M5 18H2v-6l3-1 3-5h9l4 5 1 2v5h-3M8 12q8-4 8 2 0 3-4 3H8m2.5-2.5L8 17l2.5 2.5'/>`,
  sun: `<circle class='solid' cx='12' cy='12' r='6'/><path d='M12 1v2m0 18v2M1 12h2m18 0h2M4.2 4.2l1.5 1.5m12.6 12.6 1.5 1.5m0-15.6-1.5 1.5M5.7 18.3l-1.5 1.5'/>`,
  lamps: `<path d='M11 4c7 0 11 3 11 8s-4 8-11 8Q8 12 11 4ZM6 5 2 6.5M6 9.5 2 11m4 3-4 1.5m4 3L2 20'/>`,
  turnLeft: `<path class='solid' d='M11 3 2 12l9 9v-6h11V9H11Z'/>`,
  turnRight: `<path class='solid' d='M13 3l9 9-9 9v-6H2V9h11Z'/>`,
  driveAssist: `<circle cx='12' cy='12' r='9'/><circle class='solid' cx='12' cy='12' r='2.1'/><path d='M3.1 10.4c5.8 2.2 12 2.2 17.8 0M12 14.1v6.9M9.7 13.7l-2.6 5.8M14.3 13.7l2.6 5.8'/>`,
  camera: `<rect x='1.5' y='5' width='14' height='14' rx='3'/><path d='m15.5 10 7-4v12l-7-4'/><circle class='red' cx='8.5' cy='12' r='3'/>`,
  bluetooth: `<path stroke-width='2.3' d='m5 6 13 11-7 5V2l7 5L5 18'/>`,
  wifi: `<path stroke-width='2.8' d='M2 8a15.5 15.5 0 0 1 20 0M5.5 12.2a10 10 0 0 1 13 0M9 16.3a4.6 4.6 0 0 1 6 0'/><circle class='solid' cx='12' cy='20' r='1.7'/>`,
  signal: `<path class='solid' d='M1 15h4v6H1zm6-4h4v10H7zm6-4h4v14h-4zm6-5h4v19h-4z'/>`,
  bell: `<path d='M5 10a7 7 0 0 1 14 0q0 4 2 6 1 2-1 2H4q-2 0-1-2 2-2 2-6ZM10 21q2 2 4 0M12 3V1.5'/>`,
  profile: `<circle class='solid' cx='12' cy='12' r='12'/><g class='paper'><circle cx='12' cy='9' r='4'/><path d='M5 18.6c1-6 13-6 14 0a10 10 0 0 1-14 0Z'/></g>`,
  more: `<path stroke-width='3' d='M4 12h.01M12 12h.01M20 12h.01'/>`,
  unlock: `<path d='M7 10V7a5 5 0 0 1 9.8-1.4M12 14v3'/><rect x='4.5' y='10' width='15' height='11' rx='3'/>`,
  lock: `<path d='M7 10V7a5 5 0 0 1 10 0v3M12 14v3'/><rect x='4.5' y='10' width='15' height='11' rx='3'/>`,
  trunk: `<path d='m2 15.7.4-2.8q.1-.8 1.4-1.3L8 10.4l3-2.2q2.8-1.9 6-.2l2.5 2.7 2.5.8v4.3h-1.8m-4.2 0H8m-4 0H2M17 8l5-4'/><circle cx='6' cy='16' r='2'/><circle cx='18' cy='16' r='2'/>`,
  plug: `<path d='M8 2v5m8-5v5M5 7h14v4a7 7 0 0 1-14 0ZM12 18v4'/>`,
  window: `<path d='M2 17v-3q0-1.4 1.2-2.6l5.6-5.2Q10 5 12 5h8q2 0 2 2v10ZM2 20h20m-10-8 5-5m-1 6 2-2'/>`,
  mirror: `<path d='M20 14H7q-5 0-5-4.5T7 5h5q7 0 8 9l2 4h-4l-3-4M6 11l2-2m1.5 2 3-3'/>`,
  turn: `<path stroke-width='3.2' d='M5 21V10q0-3 3-3h9'/><path class='solid' d='M14 1.5 22 7l-8 5.5Z'/>`,
  laneLeft: `<path d='M16 21v-9q0-5-5-5H5m4-4L5 7l4 4'/>`,
  laneStraight: `<path d='M12 21V3m-5 5 5-5 5 5'/>`,
  laneRight: `<path stroke-width='3.4' d='M8 21v-9q0-5 5-5h6m-4-4 4 4-4 4'/>`,
  overview: `<circle cx='5' cy='5' r='2'/><circle cx='19' cy='19' r='2'/><path d='M7 5h10.5a3.5 3.5 0 0 1 0 7h-11a3.5 3.5 0 0 0 0 7H17'/>`,
  handset: `<rect x='5.5' y='2' width='13' height='20' rx='3'/><path d='M10 18.5h4'/>`,
  headUnit: `<rect x='2' y='4' width='20' height='14' rx='3'/><path d='M8 21h8M12 18v3M6 14v-2l2-4h8l2 4v2M6 12h12'/>`,
  plate: `<rect x='1.5' y='5' width='21' height='14' rx='3'/><path d='M5 10v4m3.5-4v4m7-4v4M19 10v4'/><circle class='solid' cx='12' cy='12' r='1'/>`,
  shirt: `<path d='M8.5 3a3.5 3.5 0 0 0 7 0L22 6l-2 5-3-1v11H7V10l-3 1-2-5Z'/>`,
  waveform: `<path stroke-width='2.2' d='M2.5 10v4m4.75-8v12M12 2.5v19M16.75 7v10m4.75-7v4'/>`,
  mapLayers: `<path d='m12 2 10 5-10 5L2 7Zm-10 10 10 5 10-5M2 17l10 5 10-5'/>`,
  compass: `<path class='red' d='M12 1 18 13 12 11 6 13Z'/><path class='solid' d='M12 23 6 13 12 11 18 13Z'/>`,
  plus: `<path d='M4 12h16M12 4v16'/>`,
  minus: `<path d='M4 12h16'/>`,
  close: `<path d='m5 5 14 14M19 5 5 19'/>`,
  locate: `<path class='solid' d='M20 2.6a1 1 0 0 1 1.4 1.4l-7.8 17a1 1 0 0 1-1.9-.3L10.6 14a1 1 0 0 0-.6-.6l-6.7-1.1a1 1 0 0 1-.3-1.9Z'/>`,
  heart: `<path d='M12 21C10 19 2 14 2 8.4 2 2.8 9 1 12 6c3-5 10-3.2 10 2.4C22 14 14 19 12 21Z'/>`,
  repeat: `<path d='m15 2 3.5 3.5L15 9m3-3.5H7q-5 0-5 5V13m7 9-3.5-3.5L9 15m-3 3.5h11q5 0 5-5V11'/>`,
  shuffle: `<path d='M2 6h2q3 0 5 3m-7 9h2c7 0 7-12 14-12h3m-3-3 3 3-3 3m-4 6q2 3 5 3h2m-3-3 3 3-3 3'/>`,
  prev: `<path class='solid' d='M3 5Q3 4 4 4h1q1 0 1 1v6l13-7q2-1 2 1v14q0 2-2 1L6 13v6q0 1-1 1H4q-1 0-1-1Z'/>`,
  pause: `<g class='solid'><rect x='5' y='4' width='5' height='16' rx='1.2'/><rect x='14' y='4' width='5' height='16' rx='1.2'/></g>`,
  play: `<path class='solid' d='M6 5q0-2.2 2-1.2l12 7q2 1.2 0 2.4l-12 7Q6 21.2 6 19Z'/>`,
  queue: `<path d='M2 5h20M2 12h10M2 19h8m8-2V10l4-1'/><ellipse cx='15.7' cy='17.7' rx='2.4' ry='2.1'/>`,
  home: `<path class='solid' d='M2 10q0-1 .9-1.7l7.7-6.1q1.4-1.1 2.8 0l7.7 6.1Q22 9 22 10v9.5q0 2-2 2h-5v-7H9v7H4q-2 0-2-2Z'/>`,
  left: `<path stroke-width='2.6' d='m15 5-7 7 7 7'/>`,
  seat: `<path class='solid' d='M2 3C1 0 6-1 7 2l1 3-5 1.5Zm1 5.4 4.8-1.5 3.3 9.3 9.3-1.3c3-.4 4 4.5.6 5.1l-11 2c-2 .3-3.4-.8-4-2.6Z'/><path d='M13 12c2.6-3-2.6-5 0-8m5 8c2.6-3-2.6-5 0-8'/>`,
  fan: `<circle cx='12' cy='12' r='1.9' class='solid'/>${[0,90,180,270].map(angle=>`<path transform='rotate(${angle} 12 12)' class='solid' d='M10 9C7 4 10 1 14 1c4 0 6 4 3 5.5Q14 7 13 9Z'/>`).join('')}`,
  defrost: `<path d='M5 16 1.5 6q10.5-6 21 0L19 16'/><path stroke-width='1.7' d='M7 21c2-3-2-5 0-11m5 11c2-3-2-5 0-11m5 11c2-3-2-5 0-11'/><path class='solid' d='m7 7-2.4 4h4.8zm5 0-2.4 4h4.8zm5 0-2.4 4h4.8z'/>`,
  rearDefrost: `<path d='M4 17H3a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1h18a1 1 0 0 1 1 1v11a1 1 0 0 1-1 1h-1'/><path stroke-width='1.7' d='M7 21c2-3-2-5 0-11m5 11c2-3-2-5 0-11m5 11c2-3-2-5 0-11'/><path class='solid' d='m7 7-2.4 4h4.8zm5 0-2.4 4h4.8zm5 0-2.4 4h4.8z'/>`,
  volume: `<path class='solid' d='M2 9q0-1 1-1h3l5-4q1.5-1 1.5 1v14q0 2-1.5 1l-5-4H3q-1 0-1-1Z'/><path d='M16 8q4 4 0 8m3-11q6.5 7 0 14'/>`,
  performance: `<path d='M5 18a9 9 0 1 1 14 0M6.5 13h1M8 9l.8.8M12 7.4v1M16.5 13h1M12 15l4.3-5.7'/><circle class='solid' cx='12' cy='15' r='1.8'/>`,
  mapApp: `<path class='mapGreen' d='M0 0h24L0 19Z'/><path class='mapGold' d='M24 0v24L0 20Z'/><path class='paper' d='M0 12 18 0h6v5L0 23Z'/><path class='mapBlue' stroke-linejoin='round' d='m5 10 15-6-6 15-1.9-7Z'/>`,
  music: `<circle class='musicGold' cx='12' cy='12' r='11.7'/><path class='musicGreen' d='M12 4.5q2 4 5 5t1 5q-.2-3-4-3v4c0 5-10 6-9 1 0-2.4 3-4 6-4V5Z'/>`,
  phoneApp: `<path class='solid' d='M5 4q2-1 3 .5l2 3.4q.5 1-.6 2L8 11q1.7 3.2 5 5l1.2-1.4q1-1.1 2-.6l3.4 2q1.5 1 .4 3c-3 5-11-1-14-5C3 10 2 6 5 4Z'/>`,
  settings: `<defs>
    <linearGradient id='settingsBg' x1='0' y1='0' x2='1' y2='1'><stop offset='0' stop-color='#b4c2cb'/><stop offset='.48' stop-color='#8b9da9'/><stop offset='1' stop-color='#697988'/></linearGradient>
    <linearGradient id='settingsGear' x1='0' y1='0' x2='0' y2='1'><stop offset='0' stop-color='#f7fbfc'/><stop offset='1' stop-color='#dbe8ec'/></linearGradient>
  </defs>
  <rect width='24' height='24' rx='6.5' fill='url(#settingsBg)' stroke='none'/>
  <path fill-rule='evenodd' fill='url(#settingsGear)' stroke='url(#settingsGear)' stroke-width='.35' stroke-linejoin='round' d='M20.40 11.09L21.37 11.53L21.37 12.47L20.40 12.91L20.39 12.98L21.24 13.62L21.03 14.55L19.99 14.76L19.96 14.82L20.65 15.64L20.23 16.49L19.17 16.47L19.14 16.52L19.62 17.47L19.03 18.21L18.00 17.95L17.95 18.00L18.21 19.03L17.47 19.62L16.52 19.14L16.47 19.17L16.49 20.23L15.64 20.65L14.82 19.96L14.76 19.99L14.55 21.03L13.62 21.24L12.98 20.39L12.91 20.40L12.47 21.37L11.53 21.37L11.09 20.40L11.02 20.39L10.38 21.24L9.45 21.03L9.24 19.99L9.18 19.96L8.36 20.65L7.51 20.23L7.53 19.17L7.48 19.14L6.53 19.62L5.79 19.03L6.05 18.00L6.00 17.95L4.97 18.21L4.38 17.47L4.86 16.52L4.83 16.47L3.77 16.49L3.35 15.64L4.04 14.82L4.01 14.76L2.97 14.55L2.76 13.62L3.61 12.98L3.60 12.91L2.63 12.47L2.63 11.53L3.60 11.09L3.61 11.02L2.76 10.38L2.97 9.45L4.01 9.24L4.04 9.18L3.35 8.36L3.77 7.51L4.83 7.53L4.86 7.48L4.38 6.53L4.97 5.79L6.00 6.05L6.05 6.00L5.79 4.97L6.53 4.38L7.48 4.86L7.53 4.83L7.51 3.77L8.36 3.35L9.18 4.04L9.24 4.01L9.45 2.97L10.38 2.76L11.02 3.61L11.09 3.60L11.53 2.63L12.47 2.63L12.91 3.60L12.98 3.61L13.62 2.76L14.55 2.97L14.76 4.01L14.82 4.04L15.64 3.35L16.49 3.77L16.47 4.83L16.52 4.86L17.47 4.38L18.21 4.97L17.95 6.00L18.00 6.05L19.03 5.79L19.62 6.53L19.14 7.48L19.17 7.53L20.23 7.51L20.65 8.36L19.96 9.18L19.99 9.24L21.03 9.45L21.24 10.38L20.39 11.02ZM5.5 12a6.5 6.5 0 1 0 13 0a6.5 6.5 0 1 0-13 0Z'/>
  <circle cx='12' cy='12' r='4.3' fill='none' stroke='#ffffff' stroke-opacity='.16' stroke-width='.8'/>
  <path d='M12 12V6.8M12 12L16.5 14.6M12 12L7.5 14.6' fill='none' stroke='url(#settingsGear)' stroke-width='1.05' stroke-linecap='round'/>
  <circle cx='12' cy='12' r='1.25' fill='url(#settingsGear)' stroke='none'/>`,
  apps: `<g class='solid'><rect x='3' y='3' width='7.5' height='7.5' rx='2'/><rect x='13.5' y='3' width='7.5' height='7.5' rx='2'/><rect x='3' y='13.5' width='7.5' height='7.5' rx='2'/><rect x='13.5' y='13.5' width='7.5' height='7.5' rx='2'/></g>`
};

glyphs.next = glyphs.prev;
// 齿轮和搜索、定位共用白色描边。深色外沿使按钮在浅色道路上可见。
const gear = `<path d='M10.4 1.5h3.2l.6 2.5 1.9.8 2.2-1.3 2.2 2.2-1.3 2.2.8 1.9 2.5.6v3.2l-2.5.6-.8 1.9 1.3 2.2-2.2 2.2-2.2-1.3-1.9.8-.6 2.5h-3.2L9.8 20l-1.9-.8-2.2 1.3-2.2-2.2 1.3-2.2-.8-1.9-2.5-.6v-3.2L4 9.8l.8-1.9-1.3-2.2 2.2-2.2 2.2 1.3L9.8 4Z'/><circle cx='12' cy='12' r='3.6'/>`;
glyphs.mapGear = `<g transform='translate(1.2 1.2) scale(.9)'><g stroke='#000' opacity='.55' stroke-width='4.2'>${gear}</g><g stroke='white' stroke-width='2.05'>${gear}</g></g>`;
glyphs.right = glyphs.left;
glyphs.musicApp = `<g transform='translate(2 2) scale(.833)'>${glyphs.music}</g>`;

function paintIcon(element, name) {
  element.dataset.icon = name;
  element.innerHTML = `<svg viewBox='0 0 24 24' aria-hidden='true'>${glyphs[name]}</svg>`;
}

document.querySelectorAll('[data-icon]').forEach(element => paintIcon(element, element.dataset.icon));
