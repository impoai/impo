import { mountPreview } from './preview.mjs';
import { makeFit } from './fit.mjs';
import { WgslGlrSession } from './wgslGlrRunner.mjs';

const plan = ['c442d12f01afe56ee0fee746fff96ef6a38099c628e50c33f2ea47f3e2dacb40',29602];
const weights = ['c48cced8f22fa3b0591772f0fbac66c90d41c82d8fa5092b97685ce6ecc923c5',16653312];
const head = ['e637c26c48933e2276562d53ba225b25bb1857ccb875f1a4e203adf86e2f16b6',288684];
const models = new Map();
async function load([hash,size], signal) {
  if (models.has(hash)) return models.get(hash);
  const url = new URL('/gnm-v4/'+hash+'.bin', location.origin);
  const cache = await globalThis.caches?.open('gnm-v4').catch(() => undefined);
  const valid = async response => {
    if (!response?.ok || response.redirected || Number(response.headers.get('Content-Length')) > size) return;
    const bytes = await response.arrayBuffer();
    if (bytes.byteLength !== size) return;
    const sum = new Uint8Array(await crypto.subtle.digest('SHA-256',bytes));
    if (Array.from(sum,n => n.toString(16).padStart(2,'0')).join('') === hash) return bytes;
  };
  let bytes = await valid(await cache?.match(url).catch(() => undefined)).catch(() => undefined);
  if (!bytes) {
    bytes = await valid(await fetch(url, {signal, credentials:'omit', redirect:'error', mode:'same-origin', referrerPolicy:'no-referrer', cache:'no-store'}));
    if (!bytes) throw Error('Model unavailable');
    void cache?.put(url,new Response(bytes)).catch(() => {});
  }
  models.set(hash, bytes);
  return bytes;
}

let active;
export function motionSession(action, ask, send, preview) {
  let run;
  function close(key) {
    if (!run || key !== undefined && key !== run.key) return;
    const item=run;
    run=undefined;
    if (active===item) active=undefined;
    item.controller.abort();
    clearTimeout(item.timer);
    cancelAnimationFrame(item.frame);
    for (const track of item.stream?.getTracks() ?? []) { track.onended=track.onmute=null; track.stop(); }
    if (item.video) {
      item.video.pause();
      item.video.srcObject=null;
    }
    if (item.canvas) item.canvas.width=item.canvas.height=1;
    void item.gpu?.dispose().catch(() => {});
  }
  async function open(key) {
    const refuse = error => send({t:'reply',key,error});
    if (active || run) return refuse('busy');
    if (document.hidden || !['jaw','tilt'].includes(action)) return refuse('unavailable');
    const item = run = active = {key, controller:new AbortController()};
    const {signal}=item.controller;
    const fail = (reason='unavailable') => {
      if (signal.aborted) return;
      close(key);
      if (item.live) send({t:'motionStop',key});
      else refuse(reason);
    };
    window.addEventListener('pagehide', () => fail(), {signal});
    document.addEventListener('visibilitychange', () => { if (document.hidden) fail(); }, {signal});
    try {
      const consent = await ask(signal);
      if (signal.aborted) return;
      if (!consent) return fail('denied');
      item.timer=setTimeout(fail,60000);
      const [graph,blob,shape]=await Promise.all([plan,weights,head].map(spec=>load(spec,signal)));
      signal.throwIfAborted();
      const fit=makeFit(shape,action);
      const gpu=await WgslGlrSession.create(JSON.parse(new TextDecoder().decode(graph)),new Uint8Array(blob));
      if (signal.aborted) return void gpu.dispose().catch(()=>{});
      item.gpu=gpu;
      const stream=await navigator.mediaDevices.getUserMedia({audio:false,video:{facingMode:{ideal:'user'},width:{ideal:640},height:{ideal:480},frameRate:{ideal:20,max:30}}});
      if (signal.aborted) return stream.getTracks().forEach(track=>track.stop());
      item.stream=stream;
      for (const track of stream.getTracks()) track.onended=track.onmute=()=>fail();
      const video=item.video=document.createElement('video');
      video.muted=video.playsInline=true;
      video.addEventListener('error', () => fail(), {signal});
      if (preview) item.preview=mountPreview(preview, video, signal);
      video.srcObject=stream;
      await video.play();
      signal.throwIfAborted();
      const canvas=item.canvas=document.createElement('canvas');
      canvas.width=canvas.height=448;
      const ctx=canvas.getContext('2d',{alpha:false});
      if (!ctx) return fail();
      let last=-Infinity, at=-1;
      const arm = () => { clearTimeout(item.timer); item.timer=setTimeout(fail,6000); };
      const tick=async now=>{
        if (signal.aborted) return;
        if (document.hidden) return fail();
        try {
          if (now-last>=60 && video.readyState>=2 && video.currentTime!==at) {
            last=now;
            at=video.currentTime;
            const w=video.videoWidth,h=video.videoHeight,s=Math.min(w,h);
            ctx.drawImage(video,(w-s)/2,(h-s)/2,s,s,0,0,448,448);
            const {coords,vars}=await gpu.runCanvasGpu(canvas);
            if (signal.aborted) return;
            const value=fit(coords,vars);
            coords.fill(0);
            vars.fill(0);
            ctx.clearRect(0,0,448,448);
            arm();
            item.sample=Number.isFinite(value) ? performance.now() : -Infinity;
            item.preview?.track(Number.isFinite(value));
            send({t:'motion',key,value});
          }
          item.frame=requestAnimationFrame(tick);
        } catch { fail(); }
      };
      arm();
      item.live=true;
      send({t:'reply',key,value:true});
      item.frame=requestAnimationFrame(tick);
    } catch (error) { fail(error?.name==='NotAllowedError' ? 'denied' : 'unavailable'); }
  }
  function hit(key) {
    if (!run?.live || run !== active || run.key !== key || document.hidden || !run.preview) return;
    const now=performance.now();
    if (now-(run.sample ?? -Infinity)>500 || now-(run.hit ?? -Infinity)<240) return;
    run.hit=now;
    run.preview.hit();
  }
  return {open,close,hit};
}
