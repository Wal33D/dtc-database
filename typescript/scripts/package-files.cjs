// Puts the files that live outside this folder into the npm package.
//
// npm only packs files inside the package folder, and the database and the
// licence are kept once, at the top of the repository. "prepack" copies them
// in before the tarball is made and "postpack" removes the copies again, so a
// checkout never keeps a second, ageing copy of the database.
//
//   node scripts/package-files.cjs copy
//   node scripts/package-files.cjs clean
'use strict';

const fs = require('fs');
const path = require('path');

const packageRoot = path.join(__dirname, '..');
const repoRoot = path.join(packageRoot, '..');
const copies = [
  { from: path.join(repoRoot, 'data', 'dtc_codes.db'), to: path.join(packageRoot, 'data', 'dtc_codes.db') },
  { from: path.join(repoRoot, 'LICENSE'), to: path.join(packageRoot, 'LICENSE') }
];

function copy() {
  for (const { from, to } of copies) {
    fs.mkdirSync(path.dirname(to), { recursive: true });
    fs.copyFileSync(from, to);
  }
}

function clean() {
  for (const { to } of copies) {
    fs.rmSync(to, { force: true });
  }
  const dataDir = path.join(packageRoot, 'data');
  if (fs.existsSync(dataDir) && fs.readdirSync(dataDir).length === 0) {
    fs.rmdirSync(dataDir);
  }
}

const action = process.argv[2];
if (action === 'copy') {
  copy();
} else if (action === 'clean') {
  clean();
} else {
  console.error('usage: node scripts/package-files.cjs copy|clean');
  process.exit(1);
}
