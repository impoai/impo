// Sandboxed Electron preloads may only require built-ins, so bundle the Clerk bridge.
require('esbuild').buildSync({
  entryPoints: ['src/preload.ts'], outfile: 'build/desktop/src/preload.js',
  bundle: true, platform: 'node', format: 'cjs', target: 'node22', external: ['electron'],
});
