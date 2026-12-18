const map = document.querySelector('#map');
const streets = [
  'M-1800 395H658Q692 395 719 388L840 356',
  'M-1800 146H980M-1800 650H740M-1800 886H548',
  'M-1800 1125H430M-1800 -110H1320',
  'M-320 -950V1900M-580 -950V1900M-890 -950V1900M-1210 -950V1900',
  'M-60 -550V1700M196 -550V1690M480 -550V1670',
  'M682 -550V354Q682 380 669 408L506 737Q484 780 420 808L-280 1190',
  'M882 -550V108Q882 151 859 193L760 377'
].join('');
const ramps = 'M-260 765H94C226 765 256 593 256 538S224 473 192 473C101 473 108 661 132 716C157 773 226 797 269 795H397M230 766C105 742 115 619 115 471V25M225 25V691Q225 751 279 758L417 780';
const expressway = 'M-1800 780H408Q515 780 660 854L2400 1740';
const river = 'M1520 -568C1289 -378 1198 -154 1068 54S893 314 783 504S563 852 374 1107S169 1450 104 1700';
const route = 'M480 677V429Q480 395 514 395H648Q682 395 682 361V180Q682 146 716 146H841Q882 146 882 105V-510';

const symbols = {
  shop: `<path d='M-8-4H8L9 8H-9ZM-4-4Q-4-13 0-13T4-4'/>`,
  park: `<path d='M0-11-8 1H-5L-10 7H10L5 1H8ZM0 7V12'/>`,
  food: `<path d='M-8-9v7q3 5 6 0v-7M-5-9V9M7 9V-9Q2-9 2 2H7'/>`,
  pin: `<path d='M-8 8V-4H8V8M-10-5 0-11 10-5ZM-3 0v8m6 0v8M-10 9h20'/>`
};

function poi(horizontal, vertical, label, symbol) {
  return `<g transform='translate(${horizontal} ${vertical}) rotate(12)'>
    <circle r='18' fill='var(--${symbol})' stroke='var(--map-road)' stroke-width='3'/>
    <g class='symbol'>${symbols[symbol]}</g>
    <text class='poi ${symbol}' x='26' y='8'>${label}</text>
  </g>`;
}

function street(horizontal, vertical, label, angle = 0) {
  return `<text class='road' transform='translate(${horizontal} ${vertical}) rotate(${angle})'>${label}</text>`;
}

map.innerHTML = `<svg viewBox='0 0 960 1044' xmlns='http://www.w3.org/2000/svg'>
  <defs>
    <pattern id='district' width='274' height='242' patternUnits='userSpaceOnUse' x='197' y='146'>
      <rect width='274' height='242' class='land'/>
      <path class='blocks' d='M9 8H113V99H9ZM128 8H266V100H128ZM9 115H178V231H9ZM193 115H266V231H193Z'/>
      <path class='roofs' d='M18 20h72v16H18ZM29 45h72v16H29ZM18 70h72v16H18ZM143 20h40v32h-40Zm57 0h49v17h-49Zm0 26h49v17h-49Zm-57 17h40v21h-40Zm57 9h49v12h-49ZM20 127h65v14H20Zm0 25h65v13H20Zm0 28h65v14H20Zm0 24h65v14H20Zm79-77h62v91h-15v-74H99Zm-1 34h30v54H98Zm106-34h48v29h-48Zm0 40h48v46h-48Z'/>
      <path class='alleys' d='M121 0V109M0 108H274M185 108V244M0 0V242H274'/>
    </pattern>
    <path id='arteries' d='${streets}'/>
    <path id='ramps' d='${ramps}'/>
    <path id='expressway' d='${expressway}'/>
    <path id='riverbank' d='${river}'/>
    <path id='route' d='${route}'/>
    <path id='chevron' d='m-6 4 6-6 6 6' class='chevron'/>
  </defs>
  <g transform='rotate(-12 480 522)'>
    <rect x='-1900' y='-1500' width='4700' height='4300' fill='url(#district)'/>
    <path class='grass' d='M-122 411H167V628H-122ZM215 40H401V127H215ZM218 425H319V533H218ZM-28 815H182V870H-28ZM700-220H859V118H700Z'/>
    <path class='green' d='M-10 445Q67 396 113 478T110 618H-10ZM712-15H851V122H711Z'/>
    <path class='wood' d='M-120 168H47Q124 175 153 235T164 373H-120ZM503 415H649L546 620H503ZM700 167H841L742 362H700Z'/>
    <path class='water' d='M-20 188Q84 169 115 245T98 342Q45 380 61 286T-20 244ZM747 184H815L740 312Z'/>
    <path class='alleys' d='M-240 480H30Q100 480 120 570L145 642M262-140V130M408-170V134M227 328H481M328 149V392M359 650V767M-90 256H-8Q15 335 58 350T179 355'/>
    <g class='roads'>
      <use href='#arteries' class='curb' stroke-width='32'/>
      <use href='#arteries' class='asphalt' stroke-width='28'/>
      <use href='#riverbank' class='shore' stroke-width='164'/>
      <use href='#riverbank' class='trail' stroke-width='123'/>
      <use href='#riverbank' class='trees' stroke-width='112'/>
      <use href='#riverbank' class='trail' stroke-width='72'/>
      <use href='#riverbank' class='shore' stroke-width='66'/>
    </g>
    <path class='water' d='${river}H2650V-1500Z'/>
    <g transform='translate(550 0)'>
      <path fill='url(#district)' d='${river}H2650V-1500Z'/>
      <g class='roads'>
        <use href='#riverbank' class='shore' stroke-width='110'/>
        <use href='#riverbank' class='trail' stroke-width='66'/>
        <use href='#riverbank' class='trees' stroke-width='56'/>
      </g>
      <path class='grass' d='M735 775h245v131H735ZM1095 220h175v146h-175Z'/>
      <g class='roads'>
        <path class='asphalt' stroke-width='24' d='M475 1090 1200-54M755 668H2050M910 418H2000M1060 180H2000M605 933H2010M1030 242V1730M1280-290V1730M800 580V1770'/>
      </g>
      ${poi(875, 725, '奥体中心', 'pin')}
      ${poi(815, 837, '滨江公园', 'park')}
      ${poi(1080, 552, '印象城', 'shop')}
      ${street(975, 676, '博奥路')}
    </g>
    <g class='roads'>
      <use href='#ramps' class='curb' stroke-width='17'/>
      <use href='#ramps' class='asphalt' stroke-width='13'/>
      <use href='#expressway' class='curb' stroke-width='47'/>
      <use href='#expressway' class='asphalt' stroke-width='43'/>
      <use href='#expressway' class='highway' stroke-width='34'/>
      <use href='#expressway' class='asphalt' stroke-width='3'/>
    </g>
    ${street(99, 403, '新业路')}
    ${street(285, 658, '解放东路')}
    ${street(213, 154, '庆春东路')}
    ${street(706, 154, '庆春东路')}
    ${street(205, 251, '富春路', 90)}
    ${street(204, 500, '富春路', 90)}
    ${street(488, 286, '钱江路', 90)}
    ${street(18, 787, '秋石高架路')}
    ${street(637, 849, '西兴大桥', 27)}
    ${street(653, 457, '之江路', 116)}
    <text class='wave' transform='translate(830 609) rotate(-54)'>钱塘江</text>
    ${poi(723, 72, '江滨公园', 'park')}
    ${poi(528, 260, '杭州万象城', 'shop')}
    ${poi(246, 304, '钱江新城', 'pin')}
    ${poi(73, 290, '森林公园', 'park')}
    ${poi(258, 496, '市民中心', 'pin')}
    ${poi(278, 591, '来福士中心', 'shop')}
    ${poi(52, 562, '星巴克', 'food')}
    ${poi(528, 512, '杭州大剧院', 'pin')}
    ${poi(578, 705, '城市阳台', 'park')}
    ${poi(287, 722, '杭州洲际酒店', 'food')}
    ${poi(524, -34, '钱江世纪城', 'pin')}
    ${poi(-254, 505, '钱江国际', 'shop')}
    ${poi(-283, 227, '市民广场', 'park')}
    ${poi(-508, 572, '四季青', 'pin')}
    ${street(-394, 403, '新业路')}
    ${street(-302, 658, '解放东路')}
    <g class='roads active-route'>
      <use href='#route' class='outline' stroke-width='33'/>
      <use href='#route' class='edge' stroke-width='26'/>
      <use href='#route' class='line' stroke-width='19'/>
      <use href='#chevron' x='480' y='565'/>
      <use href='#chevron' x='480' y='488'/>
      <use href='#chevron' transform='translate(552 395) rotate(90)'/>
      <use href='#chevron' transform='translate(629 395) rotate(90)'/>
      <use href='#chevron' x='682' y='319'/>
      <use href='#chevron' x='682' y='238'/>
      <use href='#chevron' transform='translate(787 146) rotate(90)'/>
    </g>
  </g>
</svg>`;
map.insertAdjacentHTML('afterend', `<div class='position'><svg viewBox='0 0 96 96' aria-hidden='true'>
  <circle cx='48' cy='48' r='45'/><path d='M45 17q3-5 6 0l25 56q1 4-3 2L48 63 23 75q-4 2-3-2Z'/>
</svg></div>`);
