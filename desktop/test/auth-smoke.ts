/** Read-only sign-in bootstrap against the production Clerk instance, without credentials. */
import { app, BrowserWindow, session, shell } from 'electron';
import { mkdtemp, mkdir, writeFile } from 'node:fs/promises';
import { join, resolve } from 'node:path';
import { tmpdir } from 'node:os';
import { setTimeout as delay } from 'node:timers/promises';

delete process.env.IMPO_DESKTOP_DEV_URL;
delete process.env.IMPO_DESKTOP_API_ORIGIN;
async function main() {
  const directory = await mkdtemp(join(tmpdir(), 'impo-auth-smoke-'));
  require('../src/main');
  app.setPath('userData', directory);
  await app.whenReady();
  const external: string[] = [];
  shell.openExternal = async url => { const parsed = new URL(url); external.push(parsed.origin + parsed.pathname); };
  const requests: { path: string; status: number }[] = [];
  session.defaultSession.webRequest.onCompleted({ urls: ['https://clerk.impo.ai/*'] }, details => requests.push({ path: new URL(details.url).pathname, status: details.statusCode }));
  let window: BrowserWindow | undefined;
  for (let i = 0; i < 200; i++) {
    window = BrowserWindow.getAllWindows()[0];
    if (window && !window.webContents.isLoading() && await window.webContents.executeJavaScript('!!document.querySelector("input")')) break;
    await delay(100);
  }
  if (!window) throw new Error('Sign-in window was not created');
  const result = await window.webContents.executeJavaScript('({url:location.origin+location.pathname,text:document.body.innerText,inputs:Array.from(document.querySelectorAll("input")).map(i=>({type:i.type,name:i.name})),clerkLoaded:!!window.Clerk?.loaded})');
  if (process.env.IMPO_AUTH_PROBE_GOOGLE === '1') {
    await window.webContents.executeJavaScript(`window.__authErrors=[]; const originalFetch=window.fetch; window.fetch=async(...args)=>{const response=await originalFetch(...args); if(!response.ok&&response.url.includes('clerk.impo.ai')){try{const body=await response.clone().json();window.__authErrors.push(body.errors)}catch{}} return response;}; true;`);
    await window.webContents.executeJavaScript('Array.from(document.querySelectorAll("button")).find(button => button.innerText === "Google")?.click()');
    await delay(4000);
  }
  const errors = await window.webContents.executeJavaScript('(async()=>({errors:window.__authErrors,redirect:await window.__clerk_internal_electron?.oauthTransport.getRedirectUrl(),text:document.body.innerText}))()');
  console.log(JSON.stringify({ result, requests, external, errors }, null, 2));
  const out = resolve(__dirname, '../../../../.local/desktop'); await mkdir(out, { recursive: true });
  await writeFile(join(out, 'sign-in.png'), (await window.webContents.capturePage()).toPNG());
  app.exit(result.inputs.length > 0 && !requests.some(request => request.status >= 400) && (process.env.IMPO_AUTH_PROBE_GOOGLE !== '1' || external.length > 0) ? 0 : 1);
}
void main().catch(error => { console.error(error); app.exit(1); });
