/**
 * Read-only sign-in bootstrap against the production Clerk instance, without credentials.
 * IMPO_AUTH_PROBE=oauth_google|oauth_apple presses that button and checks the provider URL the
 * system browser would open; IMPO_AUTH_APPEARANCE=dark captures the dark page.
 */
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
  shell.openExternal = async url => { const parsed = new URL(url); external.push(`${parsed.origin}${parsed.pathname}?redirect_uri=${parsed.searchParams.get('redirect_uri') ?? ''}`); };
  const requests: { path: string; status: number }[] = [];
  session.defaultSession.webRequest.onCompleted({ urls: ['https://clerk.impo.ai/*'] }, details => requests.push({ path: new URL(details.url).pathname, status: details.statusCode }));
  let window: BrowserWindow | undefined;
  for (let i = 0; i < 200; i++) {
    window = BrowserWindow.getAllWindows()[0];
    if (window && !window.webContents.isLoading() && await window.webContents.executeJavaScript('document.body.innerText.includes("Continue with Apple")')) break;
    await delay(100);
  }
  if (!window) throw new Error('Sign-in window was not created');
  // IMPO_AUTH_WIDTH=390 checks the phone-width layout the Web page also has.
  if (process.env.IMPO_AUTH_WIDTH) { window.setMinimumSize(320, 480); window.setSize(Number(process.env.IMPO_AUTH_WIDTH), 844); }
  if (process.env.IMPO_AUTH_APPEARANCE) {
    await window.webContents.executeJavaScript(`localStorage.setItem('impo:appearance', ${JSON.stringify(process.env.IMPO_AUTH_APPEARANCE)}); location.reload(); true`);
    for (let i = 0; i < 200 && !await window.webContents.executeJavaScript('document.body.innerText.includes("Continue with Apple")').catch(() => false); i++) await delay(100);
  }
  await delay(500);
  const result = await window.webContents.executeJavaScript('({url:location.origin+location.pathname,text:document.body.innerText,inputs:Array.from(document.querySelectorAll("input")).map(i=>({type:i.type,name:i.name})),clerkLoaded:!!window.Clerk?.loaded})');
  const probe = process.env.IMPO_AUTH_PROBE;
  const label = probe === 'oauth_apple' ? 'Continue with Apple' : 'Continue with Google';
  if (probe) {
    await window.webContents.executeJavaScript(`window.__authErrors=[]; const originalFetch=window.fetch; window.fetch=async(...args)=>{const response=await originalFetch(...args); if(!response.ok&&response.url.includes('clerk.impo.ai')){try{const body=await response.clone().json();window.__authErrors.push(body.errors)}catch{}} return response;}; true;`);
    await window.webContents.executeJavaScript(`Array.from(document.querySelectorAll("button")).find(button => button.innerText.trim() === ${JSON.stringify(label)})?.click()`);
    await delay(4000);
  }
  const errors = await window.webContents.executeJavaScript('(async()=>({errors:window.__authErrors,redirect:await window.__clerk_internal_electron?.oauthTransport.getRedirectUrl(),text:document.body.innerText}))()');
  console.log(JSON.stringify({ result, requests, external, errors }, null, 2));
  const out = resolve(__dirname, '../../../../.local/desktop'); await mkdir(out, { recursive: true });
  await writeFile(join(out, `sign-in${probe ? `-${probe}` : ''}${process.env.IMPO_AUTH_APPEARANCE ? `-${process.env.IMPO_AUTH_APPEARANCE}` : ''}${process.env.IMPO_AUTH_WIDTH ? `-${process.env.IMPO_AUTH_WIDTH}` : ''}.png`), (await window.webContents.capturePage()).toPNG());
  app.exit(result.inputs.length > 0 && !requests.some(request => request.status >= 400) && (!probe || external.some(url => url.includes(probe === 'oauth_apple' ? 'appleid.apple.com' : 'accounts.google.com'))) ? 0 : 1);
}
void main().catch(error => { console.error(error); app.exit(1); });
