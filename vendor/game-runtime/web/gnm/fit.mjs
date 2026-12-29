// Weak-perspective pose from neutral upper-face anchors. The four columns
// are x,y,z (millimetres around the nose) and translation, for each image axis.
const points = 729, stride = points * 3;
const clamp = (x, lo, hi) => Math.max(lo, Math.min(hi, x));
const anchors = [245,246,613,60,445,59,444,242,610,26,241,609,412,240,446,61,434,49,7,46,431,4,405,19,3,197,568,538,167,5,539,168,0,436,51,569,198,186,557,58,15,430,45,443,401,27,413,182,553,452,68,20,40,466,83,425,406,1,196,567,520,149,78,8,213,67,16,199,570,181,552,185];

function pose(base, xy, variance) {
  const m = Array.from({length: 4}, () => new Float64Array(6));
  let good = 0;
  for (const i of anchors) {
    const x = xy[i*2], y = xy[i*2+1], v = variance[i];
    if (!(x >= 0 && y >= 0 && x < 448 && y < 448 && v >= 0 && v < 144)) continue;
    const r = [base[i*3], base[i*3+1]-290, base[i*3+2]-110, 1, x, y];
    for (let a=0; a<4; a++) for (let b=0; b<6; b++) m[a][b] += r[a]*r[b]/(9+v);
    good++;
  }
  if (good < 34) return;
  for (let a=0; a<4; a++) {
    const d = m[a][a];
    if (!(d > 1e-6)) return;
    for (let b=a; b<6; b++) m[a][b] /= d;
    for (let k=0; k<4; k++) if (k !== a) {
      const f = m[k][a];
      for (let b=a; b<6; b++) m[k][b] -= f*m[a][b];
    }
  }
  const [[,,,,xx,yx],[,,,,xy1,yy],[,,,,xz,yz],[,,,,cx,cy]] = m;
  const sx = Math.hypot(xx, xy1, xz), sy = Math.hypot(yx, yy, yz);
  if (!(sx > .6 && sx < 3.8 && sy > sx*.62 && sy < sx*1.5 && yy < -.45*sy && Math.abs(xx) > sx*.45)) return;
  let error = 0, count = 0;
  for (const i of anchors) if (variance[i] < 100) {
    const x=base[i*3], y=base[i*3+1]-290, z=base[i*3+2]-110;
    error += Math.hypot(xy[i*2]-cx-xx*x-xy1*y-xz*z, xy[i*2+1]-cy-yx*x-yy*y-yz*z);
    count++;
  }
  if (!(count > 28 && error/count < 12*sx)) return;
  return {xx,xy1,xz,yx,yy,yz,cx,cy,sx};
}

export function makeFit(bytes, action) {
  const base = new Float32Array(bytes.slice(0));
  for (let i=0; i<base.length; i++) base[i] *= 1000;
  const lower = [];
  for (let i=0; i<points; i++) if (base[3*i+1] < 259 && base[3*i+2] > 94) lower.push(i);
  const cols = Array.from({length: 32}, () => new Float32Array(points*2));
  const residual = new Float32Array(points*2);
  const coeff = new Float32Array(32);
  let filtered;
  function jaw(xy, variance, p) {
    const {xx,xy1,xz,yx,yy,yz,cx,cy,sx} = p;
    let good = 0;
    for (const i of lower) {
      const x=base[3*i], y=base[3*i+1]-290, z=base[3*i+2]-110;
      const a=2*i, b=a+1;
      const w = Math.sqrt(9/(9+variance[i]))/sx;
      if (w*sx > .3) good++;
      residual[a] = w*(xy[a]-cx-xx*x-xy1*y-xz*z);
      residual[b] = w*(xy[b]-cy-yx*x-yy*y-yz*z);
      for (let k=0; k<32; k++) {
        const t=(k+1)*stride+i*3, dx=base[t], dy=base[t+1], dz=base[t+2];
        cols[k][a] = w*(xx*dx+xy1*dy+xz*dz);
        cols[k][b] = w*(yx*dx+yy*dy+yz*dz);
      }
    }
    if (good < lower.length*.45) return;
    // Three coordinate-descent sweeps on the variance-weighted ridge fit.
    coeff.fill(0);
    for (let pass=0; pass<3; pass++) for (let k=0; k<32; k++) {
      const col = cols[k];
      let dot=0, norm=0;
      for (const i of lower) {
        const a=i*2, b=a+1;
        dot += residual[a]*col[a] + residual[b]*col[b];
        norm += col[a]*col[a] + col[b]*col[b];
      }
      const value = clamp((dot + coeff[k]*norm)/(norm+18), -4, 4);
      const delta = value-coeff[k];
      coeff[k] = value;
      for (const i of lower) {
        residual[2*i] -= col[2*i]*delta;
        residual[2*i+1] -= col[2*i+1]*delta;
      }
    }
    function vertex(i, axis) {
      const j = i*3+axis;
      let value = base[j];
      for (let k=0; k<32; k++) value += coeff[k]*base[(k+1)*stride+j];
      return value;
    }
    let gap = 0;
    for (const [up,down] of [[233,226],[234,227],[603,597],[320,311]]) {
      gap += Math.hypot(...[0,1,2].map(axis => vertex(up,axis)-vertex(down,axis)));
    }
    return clamp((gap/4-1.5)/15, 0, 1);
  }
  return (xy, variance) => {
    const p = pose(base, xy, variance);
    const val = p && (action === 'tilt' ? clamp(-Math.atan2(p.yx*Math.sign(p.xx), Math.abs(p.xx))/.42,-1,1) : jaw(xy,variance,p));
    if (!Number.isFinite(val)) { filtered = undefined; return null; }
    filtered = filtered === undefined ? val : .42*filtered+.58*val;
    return Math.round(filtered*32)/32;
  };
}
