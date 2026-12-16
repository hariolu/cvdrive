// Writes the map styles CVDrive draws its downloaded maps with: Protomaps' basemap
// (basemaps.js beside this file, npm @protomaps/basemaps 5.7.2, BSD-3-Clause), dark
// as the app's look, every URL inside the app so a map never reaches the internet.
//   node design/map/build_style.js
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const here = __dirname;
const out = path.join(here, '..', '..', 'app', 'src', 'main', 'assets', 'map');
const ctx = {};
vm.createContext(ctx);
vm.runInContext(fs.readFileSync(path.join(here, 'basemaps.js'), 'utf8') + ';this.basemaps = basemaps;', ctx);
const basemaps = ctx.basemaps;

// The font folders carry no spaces: an asset path is never escaped then.
const renameFonts = node => {
  if (Array.isArray(node)) return node.map(renameFonts);
  if (node && typeof node === 'object') {
    const copy = {};
    for (const [k, v] of Object.entries(node)) copy[k] = renameFonts(v);
    return copy;
  }
  return typeof node === 'string' && node.startsWith('Noto Sans ') ? node.replace(/ /g, '') : node;
};

for (const flavor of ['dark']) {  // the app's look is always dark
  const style = {
    version: 8,
    glyphs: 'asset://map/fonts/{fontstack}/{range}.pbf',
    sprite: 'asset://map/sprites/' + flavor,
    sources: {
      // Not an address on the internet: the app answers it from the downloaded map (MapTiles.kt).
      protomaps: {type: 'vector', tiles: ['https://tiles.cvdrive.invalid/{z}/{x}/{y}'], minzoom: 0, maxzoom: 13,
        attribution: '© OpenStreetMap'},
    },
    layers: renameFonts(basemaps.layers('protomaps', basemaps.namedFlavor(flavor), {lang: 'en'})),
  };
  fs.writeFileSync(path.join(out, 'style-' + flavor + '.json'), JSON.stringify(style));
  const fonts = new Set();
  JSON.stringify(style.layers).replace(/"(NotoSans[A-Za-z]+)"/g, (_, f) => fonts.add(f));
  console.log(flavor, style.layers.length, 'layers, fonts', [...fonts].join(' '));
}
