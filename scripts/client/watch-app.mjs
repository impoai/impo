import { spawn } from 'node:child_process';
import { mkdir } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
const root = fileURLToPath(new URL('../../', import.meta.url));
const [option, device] = process.argv.slice(2);
if (option !== '--simulator' || !/^[A-Fa-f0-9-]+$/.test(device ?? '')) throw new Error('Use npm run test:watch -- --simulator <UDID>');
await mkdir(new URL('../../.local/watch-session-tests/', import.meta.url), { recursive: true });
const args = ['-quiet', '-project', 'ios/App/Instant.xcodeproj', '-scheme', 'ImpoWatch', '-configuration', 'Debug',
  '-destination', `platform=watchOS Simulator,id=${device}`, '-derivedDataPath', '.local/watch-session-tests/derived-data',
  '-parallel-testing-enabled', 'NO', '-collect-test-diagnostics', 'never', '-test-timeouts-enabled', 'YES', '-default-test-execution-time-allowance', '60', '-resultBundlePath', `.local/watch-session-tests/${Date.now()}.xcresult`,
  'CODE_SIGNING_ALLOWED=YES', 'CODE_SIGN_IDENTITY=-', 'test'];
const testClass = process.env.IMPO_WATCH_TEST_CLASS;
if (testClass) {
  if (!/^[A-Za-z_][A-Za-z0-9_]*(\/[A-Za-z_][A-Za-z0-9_]*){0,2}$/.test(testClass)) throw new Error('Invalid IMPO_WATCH_TEST_CLASS');
  args.push(`-only-testing:${testClass}`);
}
const child = spawn('xcodebuild', args, { cwd: root, stdio: 'inherit' });
child.on('exit', code => { process.exitCode = code ?? 1; });
