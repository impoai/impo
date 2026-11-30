// Sandboxed Electron preloads may only require built-ins, so bundle the Clerk bridge.
require('esbuild').buildSync({
  entryPoints: ['src/preload.ts'], outfile: 'build/desktop/src/preload.js',
  bundle: true, platform: 'node', format: 'cjs', target: 'node22', external: ['electron'],
  // Release builds upload this map to Sentry and delete it before packaging (scripts/release-mac.mjs).
  sourcemap: process.env.IMPO_SENTRY_SOURCEMAPS === '1',
});
