// 更换 desktop.png 后用 Node.js 和 sharp 运行本脚本。日常构建直接使用已导出的资源。
const fs = require('node:fs');
const path = require('node:path');
const sharp = require('sharp');

const root = path.resolve(__dirname, '..');
const source = path.join(__dirname, 'desktop.png');
const densities = { ldpi: 36, mdpi: 48, hdpi: 72, xhdpi: 96, xxhdpi: 144, xxxhdpi: 192 };

async function render(size) {
  return sharp(source).resize(size).png({ compressionLevel: 9 }).toBuffer();
}

async function main() {
  for (const [density, size] of Object.entries(densities)) {
    const dir = path.join(root, 'android', 'res', 'mipmap-' + density);
    fs.mkdirSync(dir, { recursive: true });
    fs.writeFileSync(path.join(dir, 'ic_launcher.png'), await render(size));
  }

  // ICO 文件头后紧跟各尺寸的目录项和对应的 PNG 数据，256 像素在目录中编码为 0。
  const sizes = [16, 20, 24, 32, 40, 48, 64, 96, 128, 256];
  const header = Buffer.alloc(6 + 16 * sizes.length);
  header.writeUInt16LE(1, 2);
  header.writeUInt16LE(sizes.length, 4);
  const images = [];
  let offset = header.length;
  for (const [index, size] of sizes.entries()) {
    const png = await render(size);
    const entry = header.subarray(6 + 16 * index);
    entry[0] = entry[1] = size % 256;
    entry.writeUInt16LE(1, 4);
    entry.writeUInt16LE(32, 6);
    entry.writeUInt32LE(png.length, 8);
    entry.writeUInt32LE(offset, 12);
    images.push(png);
    offset += png.length;
  }
  fs.writeFileSync(path.join(root, 'windows', 'desktop.ico'), Buffer.concat([header, ...images]));
}

main();
