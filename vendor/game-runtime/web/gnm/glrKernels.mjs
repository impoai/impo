/*! gnm-tracker, Copyright (c) 2026 Nyamkhuu Demberelsuren, MIT. See NOTICE.txt. */
const WGSL_RGBA_CONV3X3_S2_RELU = (
  /* wgsl */
  `
enable f16;

struct Params {
  inH: u32,
  inW: u32,
  outH: u32,
  outW: u32,
  cOut4: u32,
  padTop: u32,
  padLeft: u32,
  _pad: u32,
};

@group(0) @binding(0) var<uniform> params: Params;
@group(0) @binding(1) var rgbaIn: texture_2d<f32>;
@group(0) @binding(2) var<storage, read> weights: array<vec4<f16>>; // [cOut, 9, 4] -> [cOut * 9] vec4<f16>
@group(0) @binding(3) var<storage, read> bias: array<vec4<f16>>;    // [cOut4]
@group(0) @binding(4) var<storage, read_write> outBuf: array<vec4<f16>>;

fn loadNormRgb(iy: i32, ix: i32) -> vec4<f32> {
  if (iy < 0 || ix < 0 || iy >= i32(params.inH) || ix >= i32(params.inW)) {
    return vec4<f32>(0.0);
  }
  let p = textureLoad(rgbaIn, vec2<i32>(ix, iy), 0);
  return vec4<f32>(
    p.r * 4.3668122 - (0.485 * 4.3668122),
    p.g * 4.4642854 - (0.456 * 4.4642854),
    p.b * 4.4444447 - (0.406 * 4.4444447),
    0.0
  );
}

@compute @workgroup_size(8, 8, 1)
fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
  let ox = gid.x;
  let oy = gid.y;
  let oc4 = gid.z;
  if (ox >= params.outW || oy >= params.outH || oc4 >= params.cOut4) {
    return;
  }

  let baseY = i32(oy * 2u) - i32(params.padTop);
  let baseX = i32(ox * 2u) - i32(params.padLeft);

  var acc = vec4<f32>(bias[oc4]);
  let c0 = oc4 * 4u;

  for (var ky: u32 = 0u; ky < 3u; ky++) {
    for (var kx: u32 = 0u; kx < 3u; kx++) {
      let pix = loadNormRgb(baseY + i32(ky), baseX + i32(kx));
      let kIdx = ky * 3u + kx;
      let w0 = vec4<f32>(weights[(c0 + 0u) * 9u + kIdx]);
      let w1 = vec4<f32>(weights[(c0 + 1u) * 9u + kIdx]);
      let w2 = vec4<f32>(weights[(c0 + 2u) * 9u + kIdx]);
      let w3 = vec4<f32>(weights[(c0 + 3u) * 9u + kIdx]);
      acc.x += dot(pix, w0);
      acc.y += dot(pix, w1);
      acc.z += dot(pix, w2);
      acc.w += dot(pix, w3);
    }
  }

  let outIdx = (oy * params.outW + ox) * params.cOut4 + oc4;
  outBuf[outIdx] = vec4<f16>(max(acc, vec4<f32>(0.0)));
}
`
);
const WGSL_FUSED_PW32_DW3X3_S2 = (
  /* wgsl */
  `
enable f16;

struct Params {
  inH: u32,
  inW: u32,
  outH: u32,
  outW: u32,
  cOut4: u32,
  _p0: u32,
  _p1: u32,
  _p2: u32,
};

@group(0) @binding(0) var<uniform> params: Params;
@group(0) @binding(1) var<storage, read> X: array<vec4<f16>>;      // [224*224, 8] vec4<f16>
@group(0) @binding(2) var<storage, read> W_pw: array<vec4<f16>>;   // [32, cOut4]
@group(0) @binding(3) var<storage, read> B_pw: array<vec4<f16>>;   // [cOut4]
@group(0) @binding(4) var<storage, read> W_dw: array<vec4<f16>>;   // [9, cOut4]
@group(0) @binding(5) var<storage, read> B_dw: array<vec4<f16>>;   // [cOut4]
@group(0) @binding(6) var<storage, read_write> Y: array<vec4<f16>>; // [112*112, cOut4]

var<workgroup> shX: array<vec4<f16>, 648>;   // 9x9 input pixels x 8 vec4<f16> (32 ch) = 5.2 KB
var<workgroup> shW: array<vec4<f16>, 256>;   // 32 rows x 8 vec4<f16> (32 out ch) = 2.0 KB
var<workgroup> shMid: array<vec4<f16>, 648>; // 9x9 expanded pixels x 8 vec4<f16> = 5.2 KB

@compute @workgroup_size(8, 16, 1)
fn main(
  @builtin(workgroup_id) wid: vec3<u32>,
  @builtin(local_invocation_id) lid: vec3<u32>
) {
  let lx = lid.x; // 0..7 (8 vec4 output channels = 32 channels)
  let ly = lid.y; // 0..15 (16 output pixels = 4x4 spatial tile)
  let tid = ly * 8u + lx; // 0..127

  let oxBase = wid.x * 4u;
  let oyBase = wid.y * 4u;
  let c4Base = wid.z * 8u;
  let inH = params.inH;
  let inW = params.inW;
  let cOut4 = params.cOut4;
  let inY0 = oyBase * 2u;
  let inX0 = oxBase * 2u;

  // 1. Load 9x9x32 input patch into shX and 32x32 PW weights into shW
  for (var i: u32 = tid; i < 648u; i += 128u) {
    let p = i >> 3u;
    let k4 = i & 7u;
    let py = p / 9u;
    let px = p - py * 9u;
    let iy = inY0 + py;
    let ix = inX0 + px;
    if (iy < inH && ix < inW) {
      shX[i] = X[(iy * inW + ix) * 8u + k4];
    } else {
      shX[i] = vec4<f16>(0.0h);
    }
  }
  for (var i: u32 = tid; i < 256u; i += 128u) {
    let r = i >> 3u;
    let c = i & 7u;
    let c4 = c4Base + c;
    if (c4 < cOut4) {
      shW[i] = W_pw[r * cOut4 + c4];
    } else {
      shW[i] = vec4<f16>(0.0h);
    }
  }
  workgroupBarrier();

  // 2. Compute PWConv (32->32) + Bias + ReLU ONCE per unique pixel in 9x9 patch into shMid
  for (var i: u32 = tid; i < 648u; i += 128u) {
    let p = i >> 3u;
    let c = i & 7u;
    let py = p / 9u;
    let px = p - py * 9u;
    let iy = inY0 + py;
    let ix = inX0 + px;
    let c4 = c4Base + c;
    if (iy < inH && ix < inW && c4 < cOut4) {
      var acc = B_pw[c4];
      let xOff = p * 8u;
      for (var k4: u32 = 0u; k4 < 8u; k4++) {
        let xv = shX[xOff + k4];
        let wb = (k4 * 4u) * 8u + c;
        acc = fma(vec4<f16>(xv.x), shW[wb + 0u], fma(vec4<f16>(xv.y), shW[wb + 8u], fma(vec4<f16>(xv.z), shW[wb + 16u], fma(vec4<f16>(xv.w), shW[wb + 24u], acc))));
      }
      shMid[i] = max(acc, vec4<f16>(0.0h));
    } else {
      shMid[i] = vec4<f16>(0.0h);
    }
  }
  workgroupBarrier();

  // 3. Compute 3x3 stride-2 DWConv + Bias + ReLU directly from shMid -> Y
  let dy = ly >> 2u;
  let dx = ly & 3u;
  let oy = oyBase + dy;
  let ox = oxBase + dx;
  let c4 = c4Base + lx;
  if (oy >= params.outH || ox >= params.outW || c4 >= cOut4) {
    return;
  }

  var dwAcc = B_dw[c4];
  let pBaseY = dy * 2u;
  let pBaseX = dx * 2u;
  for (var ky: u32 = 0u; ky < 3u; ky++) {
    let rowP = (pBaseY + ky) * 9u + pBaseX;
    let wRow = ky * 3u;
    for (var kx: u32 = 0u; kx < 3u; kx++) {
      dwAcc = fma(shMid[(rowP + kx) * 8u + lx], W_dw[(wRow + kx) * cOut4 + c4], dwAcc);
    }
  }
  Y[(oy * params.outW + ox) * cOut4 + c4] = max(dwAcc, vec4<f16>(0.0h));
}
`
);
const WGSL_DWCONV3X3 = (
  /* wgsl */
  `
enable f16;

struct Params {
  inH: u32,
  inW: u32,
  outH: u32,
  outW: u32,
  c4: u32,
  stride: u32,
  padTop: u32,
  padLeft: u32,
  act: u32,
  _p0: u32,
  _p1: u32,
  _p2: u32,
};

@group(0) @binding(0) var<uniform> params: Params;
@group(0) @binding(1) var<storage, read> inBuf: array<vec4<f16>>;
@group(0) @binding(2) var<storage, read> weights: array<vec4<f16>>; // [9, c4]
@group(0) @binding(3) var<storage, read> bias: array<vec4<f16>>;    // [c4]
@group(0) @binding(4) var<storage, read_write> outBuf: array<vec4<f16>>;

@compute @workgroup_size(16, 4, 1)
fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
  let cIdx = gid.x;
  let ox = gid.y;
  let oy = gid.z;
  if (cIdx >= params.c4 || ox >= params.outW || oy >= params.outH) {
    return;
  }

  let baseY = i32(oy * params.stride) - i32(params.padTop);
  let baseX = i32(ox * params.stride) - i32(params.padLeft);
  let c4 = params.c4;
  var acc = bias[cIdx];

  for (var ky: u32 = 0u; ky < 3u; ky++) {
    let iy = baseY + i32(ky);
    if (iy < 0 || iy >= i32(params.inH)) {
      continue;
    }
    let rowBase = u32(iy) * params.inW;
    let wRow = ky * 3u;
    for (var kx: u32 = 0u; kx < 3u; kx++) {
      let ix = baseX + i32(kx);
      if (ix < 0 || ix >= i32(params.inW)) {
        continue;
      }
      acc = fma(inBuf[(rowBase + u32(ix)) * c4 + cIdx], weights[(wRow + kx) * c4 + cIdx], acc);
    }
  }

  if (params.act == 1u) {
    acc = max(acc, vec4<f16>(0.0h));
  }
  outBuf[(oy * params.outW + ox) * c4 + cIdx] = acc;
}
`
);
const WGSL_GEMM_F16 = (
  /* wgsl */
  `
enable f16;

struct Params {
  M: u32,
  K: u32,
  N: u32,
  K4: u32,
  N4: u32,
  flags: u32, // bit 0: hasBias, bit 1: hasSkip
  act: u32,   // 0=none, 1=relu, 2=gelu(tanh)
  _pad: u32,
};

@group(0) @binding(0) var<uniform> params: Params;
@group(0) @binding(1) var<storage, read> X: array<vec4<f16>>;
@group(0) @binding(2) var<storage, read> W: array<vec4<f16>>;
@group(0) @binding(3) var<storage, read> B: array<vec4<f16>>;
@group(0) @binding(4) var<storage, read> Skip: array<vec4<f16>>;
@group(0) @binding(5) var<storage, read_write> Y: array<vec4<f16>>;

var<workgroup> As: array<vec4<f16>, 512>; // 64 rows x 8 vec4 (BK=32) = 4 KB
var<workgroup> Bs: array<vec4<f16>, 512>; // 32 rows x 16 vec4 (BN=64) = 4 KB

fn applyAct(v: vec4<f32>, act: u32) -> vec4<f32> {
  if (act == 1u) {
    return max(v, vec4<f32>(0.0));
  }
  if (act == 2u) {
    let inner = clamp(0.7978845608 * (v + 0.044715 * v * v * v), vec4<f32>(-10.0), vec4<f32>(10.0));
    return 0.5 * v * (vec4<f32>(1.0) + tanh(inner));
  }
  return v;
}

@compute @workgroup_size(8, 16, 1)
fn main(
  @builtin(workgroup_id) wid: vec3<u32>,
  @builtin(local_invocation_id) lid: vec3<u32>
) {
  let lx = lid.x; // 0..7  (each thread computes 2 vec4 cols: lx and lx+8 -> 64 N cols)
  let ly = lid.y; // 0..15 (each thread computes 4 M rows -> 64 M rows)
  let tid = ly * 8u + lx; // 0..127

  let wgCol4 = wid.x * 16u;
  let wgRow = wid.y * 64u;
  let M = params.M;
  let K = params.K;
  let K4 = params.K4;
  let N4 = params.N4;

  // 4 rows x 2 vec4<f16> cols = 32 outputs/thread in native 16-bit registers
  var acc00 = vec4<f16>(0.0h); var acc01 = vec4<f16>(0.0h);
  var acc10 = vec4<f16>(0.0h); var acc11 = vec4<f16>(0.0h);
  var acc20 = vec4<f16>(0.0h); var acc21 = vec4<f16>(0.0h);
  var acc30 = vec4<f16>(0.0h); var acc31 = vec4<f16>(0.0h);

  let c0 = lx;
  let c1 = lx + 8u;

  for (var kt: u32 = 0u; kt < K; kt += 32u) {
    let kt4 = kt >> 2u;

    // Load As tile [64, 8] vec4<f16> (4 loads per thread)
    for (var i: u32 = 0u; i < 4u; i++) {
      let idx = tid + i * 128u;
      let r = idx >> 3u;
      let col = idx & 7u;
      let gr = wgRow + r;
      let gk4 = kt4 + col;
      if (gr < M && gk4 < K4) {
        As[idx] = X[gr * K4 + gk4];
      } else {
        As[idx] = vec4<f16>(0.0h);
      }
    }

    // Load Bs tile [32, 16] vec4<f16> (4 loads per thread)
    for (var i: u32 = 0u; i < 4u; i++) {
      let idx = tid + i * 128u;
      let r = idx >> 4u;
      let col = idx & 15u;
      let gk = kt + r;
      let gn4 = wgCol4 + col;
      if (gk < K && gn4 < N4) {
        Bs[idx] = W[gk * N4 + gn4];
      } else {
        Bs[idx] = vec4<f16>(0.0h);
      }
    }

    workgroupBarrier();

    let rowBaseA = (ly * 4u) * 8u;
    for (var kk: u32 = 0u; kk < 8u; kk++) {
      let bOff = kk * 64u;
      let b00 = Bs[bOff + 0u + c0];  let b01 = Bs[bOff + 0u + c1];
      let b10 = Bs[bOff + 16u + c0]; let b11 = Bs[bOff + 16u + c1];
      let b20 = Bs[bOff + 32u + c0]; let b21 = Bs[bOff + 32u + c1];
      let b30 = Bs[bOff + 48u + c0]; let b31 = Bs[bOff + 48u + c1];

      let a0 = As[rowBaseA + 0u + kk];
      acc00 = fma(vec4<f16>(a0.x), b00, fma(vec4<f16>(a0.y), b10, fma(vec4<f16>(a0.z), b20, fma(vec4<f16>(a0.w), b30, acc00))));
      acc01 = fma(vec4<f16>(a0.x), b01, fma(vec4<f16>(a0.y), b11, fma(vec4<f16>(a0.z), b21, fma(vec4<f16>(a0.w), b31, acc01))));

      let a1 = As[rowBaseA + 8u + kk];
      acc10 = fma(vec4<f16>(a1.x), b00, fma(vec4<f16>(a1.y), b10, fma(vec4<f16>(a1.z), b20, fma(vec4<f16>(a1.w), b30, acc10))));
      acc11 = fma(vec4<f16>(a1.x), b01, fma(vec4<f16>(a1.y), b11, fma(vec4<f16>(a1.z), b21, fma(vec4<f16>(a1.w), b31, acc11))));

      let a2 = As[rowBaseA + 16u + kk];
      acc20 = fma(vec4<f16>(a2.x), b00, fma(vec4<f16>(a2.y), b10, fma(vec4<f16>(a2.z), b20, fma(vec4<f16>(a2.w), b30, acc20))));
      acc21 = fma(vec4<f16>(a2.x), b01, fma(vec4<f16>(a2.y), b11, fma(vec4<f16>(a2.z), b21, fma(vec4<f16>(a2.w), b31, acc21))));

      let a3 = As[rowBaseA + 24u + kk];
      acc30 = fma(vec4<f16>(a3.x), b00, fma(vec4<f16>(a3.y), b10, fma(vec4<f16>(a3.z), b20, fma(vec4<f16>(a3.w), b30, acc30))));
      acc31 = fma(vec4<f16>(a3.x), b01, fma(vec4<f16>(a3.y), b11, fma(vec4<f16>(a3.z), b21, fma(vec4<f16>(a3.w), b31, acc31))));
    }

    workgroupBarrier();
  }

  let col4_0 = wgCol4 + c0;
  let col4_1 = wgCol4 + c1;
  let hasBias = (params.flags & 1u) != 0u;
  let hasSkip = (params.flags & 2u) != 0u;
  let r0 = wgRow + ly * 4u;

  if (col4_0 < N4) {
    var bVec = vec4<f32>(0.0);
    if (hasBias) { bVec = vec4<f32>(B[col4_0]); }
    if (r0 < M) {
      let idx = r0 * N4 + col4_0;
      var v = vec4<f32>(acc00) + bVec;
      if (hasSkip) { v += vec4<f32>(Skip[idx]); }
      Y[idx] = vec4<f16>(applyAct(v, params.act));
    }
    if (r0 + 1u < M) {
      let idx = (r0 + 1u) * N4 + col4_0;
      var v = vec4<f32>(acc10) + bVec;
      if (hasSkip) { v += vec4<f32>(Skip[idx]); }
      Y[idx] = vec4<f16>(applyAct(v, params.act));
    }
    if (r0 + 2u < M) {
      let idx = (r0 + 2u) * N4 + col4_0;
      var v = vec4<f32>(acc20) + bVec;
      if (hasSkip) { v += vec4<f32>(Skip[idx]); }
      Y[idx] = vec4<f16>(applyAct(v, params.act));
    }
    if (r0 + 3u < M) {
      let idx = (r0 + 3u) * N4 + col4_0;
      var v = vec4<f32>(acc30) + bVec;
      if (hasSkip) { v += vec4<f32>(Skip[idx]); }
      Y[idx] = vec4<f16>(applyAct(v, params.act));
    }
  }

  if (col4_1 < N4) {
    var bVec = vec4<f32>(0.0);
    if (hasBias) { bVec = vec4<f32>(B[col4_1]); }
    if (r0 < M) {
      let idx = r0 * N4 + col4_1;
      var v = vec4<f32>(acc01) + bVec;
      if (hasSkip) { v += vec4<f32>(Skip[idx]); }
      Y[idx] = vec4<f16>(applyAct(v, params.act));
    }
    if (r0 + 1u < M) {
      let idx = (r0 + 1u) * N4 + col4_1;
      var v = vec4<f32>(acc11) + bVec;
      if (hasSkip) { v += vec4<f32>(Skip[idx]); }
      Y[idx] = vec4<f16>(applyAct(v, params.act));
    }
    if (r0 + 2u < M) {
      let idx = (r0 + 2u) * N4 + col4_1;
      var v = vec4<f32>(acc21) + bVec;
      if (hasSkip) { v += vec4<f32>(Skip[idx]); }
      Y[idx] = vec4<f16>(applyAct(v, params.act));
    }
    if (r0 + 3u < M) {
      let idx = (r0 + 3u) * N4 + col4_1;
      var v = vec4<f32>(acc31) + bVec;
      if (hasSkip) { v += vec4<f32>(Skip[idx]); }
      Y[idx] = vec4<f16>(applyAct(v, params.act));
    }
  }
}
`
);
const WGSL_GEMM_32X32_F16 = (
  /* wgsl */
  `
enable f16;

struct Params {
  M: u32,
  K: u32,
  N: u32,
  K4: u32,
  N4: u32,
  flags: u32, // bit 0: hasBias, bit 1: hasSkip
  act: u32,   // 0=none, 1=relu, 2=gelu(tanh)
  _pad: u32,
};

@group(0) @binding(0) var<uniform> params: Params;
@group(0) @binding(1) var<storage, read> X: array<vec4<f16>>;
@group(0) @binding(2) var<storage, read> W: array<vec4<f16>>;
@group(0) @binding(3) var<storage, read> B: array<vec4<f16>>;
@group(0) @binding(4) var<storage, read> Skip: array<vec4<f16>>;
@group(0) @binding(5) var<storage, read_write> Y: array<vec4<f16>>;

var<workgroup> As: array<vec4<f16>, 256>; // 32 rows x 8 vec4 (BK=32) = 2 KB
var<workgroup> Bs: array<vec4<f16>, 256>; // 32 rows x 8 vec4 (BN=32) = 2 KB

fn applyAct(v: vec4<f32>, act: u32) -> vec4<f32> {
  if (act == 1u) {
    return max(v, vec4<f32>(0.0));
  }
  if (act == 2u) {
    let inner = clamp(0.7978845608 * (v + 0.044715 * v * v * v), vec4<f32>(-10.0), vec4<f32>(10.0));
    return 0.5 * v * (vec4<f32>(1.0) + tanh(inner));
  }
  return v;
}

@compute @workgroup_size(8, 8, 1)
fn main(
  @builtin(workgroup_id) wid: vec3<u32>,
  @builtin(local_invocation_id) lid: vec3<u32>
) {
  let lx = lid.x; // 0..7 (8 vec4 cols = 32 N cols)
  let ly = lid.y; // 0..7 (4 M rows/thread = 32 M rows)
  let tid = ly * 8u + lx; // 0..63

  let wgCol4 = wid.x * 8u;
  let wgRow = wid.y * 32u;
  let M = params.M;
  let K = params.K;
  let K4 = params.K4;
  let N4 = params.N4;

  var acc0 = vec4<f16>(0.0h);
  var acc1 = vec4<f16>(0.0h);
  var acc2 = vec4<f16>(0.0h);
  var acc3 = vec4<f16>(0.0h);

  for (var kt: u32 = 0u; kt < K; kt += 32u) {
    let kt4 = kt >> 2u;

    for (var i: u32 = 0u; i < 4u; i++) {
      let idx = tid + i * 64u;
      let r = idx >> 3u;
      let col = idx & 7u;
      let gr = wgRow + r;
      let gk4 = kt4 + col;
      if (gr < M && gk4 < K4) {
        As[idx] = X[gr * K4 + gk4];
      } else {
        As[idx] = vec4<f16>(0.0h);
      }

      let gk = kt + r;
      let gn4 = wgCol4 + col;
      if (gk < K && gn4 < N4) {
        Bs[idx] = W[gk * N4 + gn4];
      } else {
        Bs[idx] = vec4<f16>(0.0h);
      }
    }

    workgroupBarrier();

    let rowBaseA = (ly * 4u) * 8u;
    for (var kk: u32 = 0u; kk < 8u; kk++) {
      let bOff = kk * 32u;
      let b0 = Bs[bOff + 0u + lx];
      let b1 = Bs[bOff + 8u + lx];
      let b2 = Bs[bOff + 16u + lx];
      let b3 = Bs[bOff + 24u + lx];

      let a0 = As[rowBaseA + 0u + kk];
      acc0 = fma(vec4<f16>(a0.x), b0, fma(vec4<f16>(a0.y), b1, fma(vec4<f16>(a0.z), b2, fma(vec4<f16>(a0.w), b3, acc0))));

      let a1 = As[rowBaseA + 8u + kk];
      acc1 = fma(vec4<f16>(a1.x), b0, fma(vec4<f16>(a1.y), b1, fma(vec4<f16>(a1.z), b2, fma(vec4<f16>(a1.w), b3, acc1))));

      let a2 = As[rowBaseA + 16u + kk];
      acc2 = fma(vec4<f16>(a2.x), b0, fma(vec4<f16>(a2.y), b1, fma(vec4<f16>(a2.z), b2, fma(vec4<f16>(a2.w), b3, acc2))));

      let a3 = As[rowBaseA + 24u + kk];
      acc3 = fma(vec4<f16>(a3.x), b0, fma(vec4<f16>(a3.y), b1, fma(vec4<f16>(a3.z), b2, fma(vec4<f16>(a3.w), b3, acc3))));
    }

    workgroupBarrier();
  }

  let col4 = wgCol4 + lx;
  if (col4 >= N4) {
    return;
  }
  let hasBias = (params.flags & 1u) != 0u;
  let hasSkip = (params.flags & 2u) != 0u;
  var bVec = vec4<f32>(0.0);
  if (hasBias) { bVec = vec4<f32>(B[col4]); }
  let r0 = wgRow + ly * 4u;

  if (r0 < M) {
    let idx = r0 * N4 + col4;
    var v = vec4<f32>(acc0) + bVec;
    if (hasSkip) { v += vec4<f32>(Skip[idx]); }
    Y[idx] = vec4<f16>(applyAct(v, params.act));
  }
  if (r0 + 1u < M) {
    let idx = (r0 + 1u) * N4 + col4;
    var v = vec4<f32>(acc1) + bVec;
    if (hasSkip) { v += vec4<f32>(Skip[idx]); }
    Y[idx] = vec4<f16>(applyAct(v, params.act));
  }
  if (r0 + 2u < M) {
    let idx = (r0 + 2u) * N4 + col4;
    var v = vec4<f32>(acc2) + bVec;
    if (hasSkip) { v += vec4<f32>(Skip[idx]); }
    Y[idx] = vec4<f16>(applyAct(v, params.act));
  }
  if (r0 + 3u < M) {
    let idx = (r0 + 3u) * N4 + col4;
    var v = vec4<f32>(acc3) + bVec;
    if (hasSkip) { v += vec4<f32>(Skip[idx]); }
    Y[idx] = vec4<f16>(applyAct(v, params.act));
  }
}
`
);
const WGSL_SPATIAL_POOL = (
  /* wgsl */
  `
enable f16;

struct Params {
  mode: u32, // 0 = pool H (28x28 -> 10x28), 1 = pool W (10x28 -> 10x10)
  dim0: u32, // inH=28 (mode 0) or outH=10 (mode 1)
  dim1: u32, // inW=28
  dimOut: u32, // outH=10 (mode 0) or outW=10 (mode 1)
  c4: u32,   // 64 (256/4)
  _p0: u32,
  _p1: u32,
  _p2: u32,
};

@group(0) @binding(0) var<uniform> params: Params;
@group(0) @binding(1) var<storage, read> X: array<vec4<f16>>;
@group(0) @binding(2) var<storage, read> P: array<f16>; // [28, 10]
@group(0) @binding(3) var<storage, read_write> Y: array<vec4<f16>>;

@compute @workgroup_size(64, 1, 1)
fn main(
  @builtin(workgroup_id) wid: vec3<u32>,
  @builtin(local_invocation_id) lid: vec3<u32>
) {
  let cIdx = lid.x;
  if (cIdx >= params.c4) {
    return;
  }
  let c4 = params.c4;

  if (params.mode == 0u) {
    let oh = wid.x; // 0..9
    let w = wid.y;  // 0..27
    var acc = vec4<f32>(0.0);
    for (var h: u32 = 0u; h < params.dim0; h++) {
      let weight = f32(P[h * params.dimOut + oh]);
      acc = fma(vec4<f32>(X[(h * params.dim1 + w) * c4 + cIdx]), vec4<f32>(weight), acc);
    }
    Y[(oh * params.dim1 + w) * c4 + cIdx] = vec4<f16>(acc);
  } else {
    let oh = wid.x; // 0..9
    let ow = wid.y; // 0..9
    var acc = vec4<f32>(0.0);
    for (var w: u32 = 0u; w < params.dim1; w++) {
      let weight = f32(P[w * params.dimOut + ow]);
      acc = fma(vec4<f32>(X[(oh * params.dim1 + w) * c4 + cIdx]), vec4<f32>(weight), acc);
    }
    Y[(oh * params.dimOut + ow) * c4 + cIdx] = vec4<f16>(acc);
  }
}
`
);
const WGSL_LAYERNORM_F16 = (
  /* wgsl */
  `
enable f16;

struct Params {
  rows: u32,
  flags: u32, // bit 0: hasSkip, bit 1: hasBias, bit 2: writeSumOut
  eps: f32,
  _pad: u32,
};

@group(0) @binding(0) var<uniform> params: Params;
@group(0) @binding(1) var<storage, read> X: array<vec4<f16>>;
@group(0) @binding(2) var<storage, read> Skip: array<vec4<f16>>;
@group(0) @binding(3) var<storage, read> Bias: array<vec4<f16>>;
@group(0) @binding(4) var<storage, read> Gamma: array<vec4<f16>>;
@group(0) @binding(5) var<storage, read> Beta: array<vec4<f16>>;
@group(0) @binding(6) var<storage, read_write> Out: array<vec4<f16>>;
@group(0) @binding(7) var<storage, read_write> SumOut: array<vec4<f16>>;

var<workgroup> shSum: array<f32, 64>;
var<workgroup> shSq: array<f32, 64>;

@compute @workgroup_size(64, 1, 1)
fn main(
  @builtin(workgroup_id) wid: vec3<u32>,
  @builtin(local_invocation_id) lid: vec3<u32>
) {
  let row = wid.x;
  let tid = lid.x; // 0..63 (each handles 1 vec4<f16> of D=256)
  if (row >= params.rows) {
    return;
  }

  let idx = row * 64u + tid;
  var v = vec4<f32>(X[idx]);
  if ((params.flags & 1u) != 0u) {
    v += vec4<f32>(Skip[idx]);
  }
  if ((params.flags & 2u) != 0u) {
    v += vec4<f32>(Bias[tid]);
  }
  if ((params.flags & 4u) != 0u) {
    SumOut[idx] = vec4<f16>(v);
  }

  shSum[tid] = v.x + v.y + v.z + v.w;
  shSq[tid] = dot(v, v);
  workgroupBarrier();

  for (var s: u32 = 32u; s > 0u; s >>= 1u) {
    if (tid < s) {
      shSum[tid] += shSum[tid + s];
      shSq[tid] += shSq[tid + s];
    }
    workgroupBarrier();
  }
  let mean = shSum[0] * (1.0 / 256.0);
  let variance = max(shSq[0] * (1.0 / 256.0) - mean * mean, 0.0);
  let invStd = inverseSqrt(variance + params.eps);

  let g = vec4<f32>(Gamma[tid]);
  let b = vec4<f32>(Beta[tid]);
  Out[idx] = vec4<f16>((v - vec4<f32>(mean)) * invStd * g + b);
}
`
);
const WGSL_MHA_F16 = (
  /* wgsl */
  `
enable f16;

struct Params {
  Sq: u32,
  Sk: u32,
  numHeads: u32,
  qkD4: u32,
  vD4: u32,
  qStride4: u32,
  qOffset4: u32,
  kStride4: u32,
  kOffset4: u32,
  vStride4: u32,
  vOffset4: u32,
  hasQBias: u32,
};

@group(0) @binding(0) var<uniform> params: Params;
@group(0) @binding(1) var<storage, read> Q: array<vec4<f16>>;
@group(0) @binding(2) var<storage, read> K: array<vec4<f16>>;
@group(0) @binding(3) var<storage, read> V: array<vec4<f16>>;
@group(0) @binding(4) var<storage, read> Bias: array<vec4<f16>>;
@group(0) @binding(5) var<storage, read_write> Out: array<vec4<f16>>;

var<workgroup> shQ: array<vec4<f16>, 64>;   // 4 rows x up to 16 vec4<f16>
var<workgroup> shScores: array<f32, 512>;   // 4 rows x 128 keys
var<workgroup> shRed: array<f32, 64>;

@compute @workgroup_size(64, 1, 1)
fn main(
  @builtin(workgroup_id) wid: vec3<u32>,
  @builtin(local_invocation_id) lid: vec3<u32>
) {
  let qBase = wid.x * 4u;
  let head = wid.y;
  let tid = lid.x; // 0..63
  let Sq = params.Sq;
  if (qBase >= Sq || head >= params.numHeads) {
    return;
  }

  let qkD4 = params.qkD4;
  let vD4 = params.vD4;
  let Sk = params.Sk;

  // 1. Collaboratively load 4 Q rows into shared memory (16 vec4/row)
  let qR = tid >> 4u; // 0..3
  let qD = tid & 15u; // 0..15
  if (qBase + qR < Sq && qD < qkD4) {
    let qIdx = (qBase + qR) * params.qStride4 + params.qOffset4 + head * qkD4 + qD;
    var qv = Q[qIdx];
    if (params.hasQBias != 0u) {
      qv += Bias[head * qkD4 + qD];
    }
    shQ[tid] = qv;
  } else {
    shQ[tid] = vec4<f16>(0.0h);
  }
  workgroupBarrier();

  // 2. Compute Q @ K^T for all 4 rows reusing each loaded K[k] 4x
  let kHeadOff = params.kOffset4 + head * qkD4;
  let k0 = tid;
  let k1 = tid + 64u;

  var s0_0 = -1e30; var s0_1 = -1e30; var s0_2 = -1e30; var s0_3 = -1e30;
  if (k0 < Sk) {
    var a0 = 0.0; var a1 = 0.0; var a2 = 0.0; var a3 = 0.0;
    let kBase = k0 * params.kStride4 + kHeadOff;
    for (var d: u32 = 0u; d < qkD4; d++) {
      let kv = vec4<f32>(K[kBase + d]);
      a0 += dot(vec4<f32>(shQ[0u + d]), kv);
      a1 += dot(vec4<f32>(shQ[16u + d]), kv);
      a2 += dot(vec4<f32>(shQ[32u + d]), kv);
      a3 += dot(vec4<f32>(shQ[48u + d]), kv);
    }
    s0_0 = a0; s0_1 = a1; s0_2 = a2; s0_3 = a3;
  }

  var s1_0 = -1e30; var s1_1 = -1e30; var s1_2 = -1e30; var s1_3 = -1e30;
  if (k1 < Sk) {
    var a0 = 0.0; var a1 = 0.0; var a2 = 0.0; var a3 = 0.0;
    let kBase = k1 * params.kStride4 + kHeadOff;
    for (var d: u32 = 0u; d < qkD4; d++) {
      let kv = vec4<f32>(K[kBase + d]);
      a0 += dot(vec4<f32>(shQ[0u + d]), kv);
      a1 += dot(vec4<f32>(shQ[16u + d]), kv);
      a2 += dot(vec4<f32>(shQ[32u + d]), kv);
      a3 += dot(vec4<f32>(shQ[48u + d]), kv);
    }
    s1_0 = a0; s1_1 = a1; s1_2 = a2; s1_3 = a3;
  }

  // 3. Exact f32 softmax for each of the 4 query rows
  for (var r: u32 = 0u; r < 4u; r++) {
    if (qBase + r >= Sq) {
      break;
    }
    var sa = s0_0; var sb = s1_0;
    if (r == 1u) { sa = s0_1; sb = s1_1; }
    else if (r == 2u) { sa = s0_2; sb = s1_2; }
    else if (r == 3u) { sa = s0_3; sb = s1_3; }

    shRed[tid] = max(sa, sb);
    workgroupBarrier();
    for (var step: u32 = 32u; step > 0u; step >>= 1u) {
      if (tid < step) {
        shRed[tid] = max(shRed[tid], shRed[tid + step]);
      }
      workgroupBarrier();
    }
    let rowMax = shRed[0];
    workgroupBarrier();

    var e0 = 0.0;
    var e1 = 0.0;
    if (k0 < Sk) { e0 = exp(sa - rowMax); }
    if (k1 < Sk) { e1 = exp(sb - rowMax); }

    shRed[tid] = e0 + e1;
    workgroupBarrier();
    for (var step: u32 = 32u; step > 0u; step >>= 1u) {
      if (tid < step) {
        shRed[tid] += shRed[tid + step];
      }
      workgroupBarrier();
    }
    let invSum = 1.0 / max(shRed[0], 1e-20);
    let rOff = r * 128u;
    if (k0 < Sk) { shScores[rOff + k0] = e0 * invSum; }
    if (k1 < Sk) { shScores[rOff + k1] = e1 * invSum; }
    workgroupBarrier();
  }

  // 4. Weighted sum over V reusing each loaded V[k] across all 4 query rows!
  if (tid < vD4) {
    let vHeadOff = params.vOffset4 + head * vD4 + tid;
    var acc0 = vec4<f32>(0.0);
    var acc1 = vec4<f32>(0.0);
    var acc2 = vec4<f32>(0.0);
    var acc3 = vec4<f32>(0.0);
    for (var k: u32 = 0u; k < Sk; k++) {
      let vv = vec4<f32>(V[k * params.vStride4 + vHeadOff]);
      acc0 = fma(vec4<f32>(shScores[0u + k]), vv, acc0);
      acc1 = fma(vec4<f32>(shScores[128u + k]), vv, acc1);
      acc2 = fma(vec4<f32>(shScores[256u + k]), vv, acc2);
      acc3 = fma(vec4<f32>(shScores[384u + k]), vv, acc3);
    }
    let outStride4 = params.numHeads * vD4;
    let outCol = head * vD4 + tid;
    if (qBase + 0u < Sq) { Out[(qBase + 0u) * outStride4 + outCol] = vec4<f16>(acc0); }
    if (qBase + 1u < Sq) { Out[(qBase + 1u) * outStride4 + outCol] = vec4<f16>(acc1); }
    if (qBase + 2u < Sq) { Out[(qBase + 2u) * outStride4 + outCol] = vec4<f16>(acc2); }
    if (qBase + 3u < Sq) { Out[(qBase + 3u) * outStride4 + outCol] = vec4<f16>(acc3); }
  }
}
`
);
const WGSL_CONCAT_ROWS_F16 = (
  /* wgsl */
  `
enable f16;

struct Params {
  rowsA: u32,
  rowsB: u32,
  dim4: u32,
  _pad: u32,
};

@group(0) @binding(0) var<uniform> params: Params;
@group(0) @binding(1) var<storage, read> A: array<vec4<f16>>;
@group(0) @binding(2) var<storage, read> B: array<vec4<f16>>;
@group(0) @binding(3) var<storage, read_write> Out: array<vec4<f16>>;

@compute @workgroup_size(64, 1, 1)
fn main(
  @builtin(workgroup_id) wid: vec3<u32>,
  @builtin(local_invocation_id) lid: vec3<u32>
) {
  let row = wid.x;
  let col4 = lid.x;
  let totalRows = params.rowsA + params.rowsB;
  if (row >= totalRows || col4 >= params.dim4) {
    return;
  }
  let dim4 = params.dim4;
  if (row < params.rowsA) {
    Out[row * dim4 + col4] = A[row * dim4 + col4];
  } else {
    Out[row * dim4 + col4] = B[(row - params.rowsA) * dim4 + col4];
  }
}
`
);
const WGSL_HEAD_GEMM_F32 = (
  /* wgsl */
  `
enable f16;

struct Params {
  M: u32,
  K4: u32,
  N: u32,
  accum: u32,
};

@group(0) @binding(0) var<uniform> params: Params;
@group(0) @binding(1) var<storage, read> X: array<vec4<f16>>;
@group(0) @binding(2) var<storage, read> W: array<f32>; // [K, N]
@group(0) @binding(3) var<storage, read> B: array<f32>; // [N]
@group(0) @binding(4) var<storage, read_write> Y: array<f32>; // [M, N]

@compute @workgroup_size(64, 1, 1)
fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
  let row = gid.x;
  if (row >= params.M) {
    return;
  }
  let K4 = params.K4;
  let N = params.N;
  let xBase = row * K4;

  for (var col: u32 = 0u; col < N; col++) {
    var acc = B[col];
    for (var k4: u32 = 0u; k4 < K4; k4++) {
      let xv = vec4<f32>(X[xBase + k4]);
      let k = k4 * 4u;
      acc = fma(xv.x, W[(k + 0u) * N + col], acc);
      acc = fma(xv.y, W[(k + 1u) * N + col], acc);
      acc = fma(xv.z, W[(k + 2u) * N + col], acc);
      acc = fma(xv.w, W[(k + 3u) * N + col], acc);
    }
    let outIdx = row * N + col;
    if (params.accum != 0u) {
      Y[outIdx] += acc;
    } else {
      Y[outIdx] = acc;
    }
  }
}
`
);
export {
  WGSL_CONCAT_ROWS_F16,
  WGSL_DWCONV3X3,
  WGSL_FUSED_PW32_DW3X3_S2,
  WGSL_GEMM_32X32_F16,
  WGSL_GEMM_F16,
  WGSL_HEAD_GEMM_F32,
  WGSL_LAYERNORM_F16,
  WGSL_MHA_F16,
  WGSL_RGBA_CONV3X3_S2_RELU,
  WGSL_SPATIAL_POOL
};
