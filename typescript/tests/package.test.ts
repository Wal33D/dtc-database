import { execFileSync, execSync } from 'child_process';
import * as fs from 'fs';
import * as os from 'os';
import * as path from 'path';

/**
 * Packs the npm package the way `npm publish` would and checks what a user
 * gets after `npm install`: the database and the licence are inside, and
 * `new DTCDatabase()` with no arguments finds the database.
 */
describe('npm package', () => {
  const packageRoot = path.join(__dirname, '..');
  const repoRoot = path.join(packageRoot, '..');
  let workDir: string;
  let installed: string;

  beforeAll(() => {
    workDir = fs.mkdtempSync(path.join(os.tmpdir(), 'dtc-pack-'));
    execSync(`npm pack --silent --pack-destination "${workDir}"`, {
      cwd: packageRoot,
      stdio: 'pipe'
    });
    const tarball = fs.readdirSync(workDir).find(name => name.endsWith('.tgz'));
    if (!tarball) throw new Error('npm pack produced no tarball');
    execFileSync('tar', ['-xzf', tarball], { cwd: workDir });

    // Lay the unpacked package out as npm install does.
    installed = path.join(workDir, 'node_modules', '@wal33d', 'dtc-database');
    fs.mkdirSync(path.dirname(installed), { recursive: true });
    fs.renameSync(path.join(workDir, 'package'), installed);
  }, 120000);

  afterAll(() => {
    if (workDir) fs.rmSync(workDir, { recursive: true, force: true });
  });

  test('contains the current database', () => {
    const packed = fs.readFileSync(path.join(installed, 'data', 'dtc_codes.db'));
    const source = fs.readFileSync(path.join(repoRoot, 'data', 'dtc_codes.db'));
    expect(packed.equals(source)).toBe(true);
  });

  test('contains the licence', () => {
    const packed = fs.readFileSync(path.join(installed, 'LICENSE'));
    const source = fs.readFileSync(path.join(repoRoot, 'LICENSE'));
    expect(packed.equals(source)).toBe(true);
  });

  test('contains the built code and its types', () => {
    const manifest = JSON.parse(fs.readFileSync(path.join(installed, 'package.json'), 'utf8'));
    expect(fs.existsSync(path.join(installed, manifest.main))).toBe(true);
    expect(fs.existsSync(path.join(installed, manifest.types))).toBe(true);
  });

  test('new DTCDatabase() works from node_modules without a dbPath', () => {
    const script = `
      const { DTCDatabase } = require('@wal33d/dtc-database');
      const db = new DTCDatabase();
      process.stdout.write(String(db.getDescription('P0420')));
      db.close();
    `;
    // better-sqlite3 is not inside the tarball; take it from this checkout.
    const output = execFileSync(process.execPath, ['-e', script], {
      cwd: workDir,
      env: { ...process.env, NODE_PATH: path.join(packageRoot, 'node_modules') },
      encoding: 'utf8'
    });
    expect(output).toMatch(/catalyst/i);
  });

  test('packing leaves no copied files behind in the checkout', () => {
    expect(fs.existsSync(path.join(packageRoot, 'data'))).toBe(false);
    expect(fs.existsSync(path.join(packageRoot, 'LICENSE'))).toBe(false);
  });
});
