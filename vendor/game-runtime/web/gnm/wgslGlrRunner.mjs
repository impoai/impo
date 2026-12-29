/*! gnm-tracker, Copyright (c) 2026 Nyamkhuu Demberelsuren, MIT. See NOTICE.txt. */
import {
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
} from "./glrKernels.mjs";
const GLR_LANDMARKS = 729;
const COORDS_BYTES = GLR_LANDMARKS * 2 * 4;
const VARS_BYTES = GLR_LANDMARKS * 1 * 4;
const UNIFORM_STRIDE = 256;
function ceilDiv(a, b) {
  return Math.ceil(a / b);
}
function decodeGlrRawOutputs(rawCoords, rawLogVars, outCoords, outVars) {
  const n2 = GLR_LANDMARKS * 2;
  for (let i = 0; i < n2; i++) {
    const x = rawCoords[i];
    const ax = x < 0 ? -x : x;
    let unwarp;
    if (ax <= 1) {
      unwarp = x;
    } else {
      const clamped = ax < 1.9999999 ? ax : 1.9999999;
      const sgn = x > 0 ? 1 : x < 0 ? -1 : 0;
      unwarp = sgn / (2 - clamped);
    }
    outCoords[i] = (unwarp + 1) * 223.5;
  }
  for (let i = 0; i < GLR_LANDMARKS; i++) {
    outVars[i] = Math.exp(rawLogVars[i]) * 50176;
  }
}
class WgslGlrSession {
  inputSize;
  dispatchCount;
  device;
  ownsDevice;
  weightsBuf;
  uniformsBuf;
  actBufs;
  rgbaInTex;
  rawCoordsBuf;
  rawVarsBuf;
  readCoordsBuf;
  readVarsBuf;
  dummyReadBuf;
  dummyWriteBuf;
  dispatches;
  rgbaBytes;
  outCoords = new Float32Array(GLR_LANDMARKS * 2);
  outVars = new Float32Array(GLR_LANDMARKS);
  inFlight = Promise.resolve();
  disposed = false;
  lostReason = null;
  constructor(device, ownsDevice, inputSize, weightsBuf, uniformsBuf, actBufs, rgbaInTex, rawCoordsBuf, rawVarsBuf, readCoordsBuf, readVarsBuf, dummyReadBuf, dummyWriteBuf, dispatches) {
    this.device = device;
    this.ownsDevice = ownsDevice;
    this.inputSize = inputSize;
    this.rgbaBytes = inputSize * inputSize * 4;
    this.weightsBuf = weightsBuf;
    this.uniformsBuf = uniformsBuf;
    this.actBufs = actBufs;
    this.rgbaInTex = rgbaInTex;
    this.rawCoordsBuf = rawCoordsBuf;
    this.rawVarsBuf = rawVarsBuf;
    this.readCoordsBuf = readCoordsBuf;
    this.readVarsBuf = readVarsBuf;
    this.dummyReadBuf = dummyReadBuf;
    this.dummyWriteBuf = dummyWriteBuf;
    this.dispatches = dispatches;
    this.dispatchCount = dispatches.length;
    void device.lost.then((info) => {
      this.lostReason = info.message || info.reason || "unknown reason";
    });
  }
  assertUsable() {
    if (this.disposed) throw new Error("WgslGlrSession disposed");
    if (this.lostReason !== null) throw new Error(`WebGPU device lost: ${this.lostReason}`);
  }
  static async create(plan, weightsBytes, externalDevice) {
    let device;
    let ownsDevice = false;
    if (externalDevice && externalDevice.features.has("shader-f16")) {
      device = externalDevice;
    } else {
      const gpu = navigator.gpu;
      if (!gpu) {
        throw new Error("WebGPU unavailable");
      }
      const adapter = await gpu.requestAdapter({ powerPreference: "high-performance" });
      if (!adapter) {
        throw new Error("No WebGPU adapter");
      }
      if (!adapter.features.has("shader-f16")) {
        throw new Error("WebGPU shader-f16 unsupported");
      }
      device = await adapter.requestDevice({
        requiredFeatures: ["shader-f16"]
      });
      ownsDevice = true;
    }
    const created = [];
    device.pushErrorScope("validation");
    let session = null;
    let failure = null;
    try {
      session = await WgslGlrSession.build(device, ownsDevice, plan, weightsBytes, created);
    } catch (err) {
      failure = err;
    }
    const validationErr = await device.popErrorScope().catch(() => null);
    if (validationErr) failure ??= new Error(`WGSL validation error: ${validationErr.message}`);
    if (!session || failure) {
      for (const resource of created) resource.destroy();
      if (ownsDevice) device.destroy();
      throw failure;
    }
    return session;
  }
  static async build(device, ownsDevice, plan, weightsBytes, created) {
    const makeBuffer = (descriptor) => {
      const buffer = device.createBuffer(descriptor);
      created.push(buffer);
      return buffer;
    };
    const makePipeline = async (label, code) => {
      const module = device.createShaderModule({ label, code });
      if (typeof module.getCompilationInfo === "function") {
        const info = await module.getCompilationInfo();
        const errs = info.messages.filter((m) => m.type === "error");
        if (errs.length > 0) {
          throw new Error(
            `WGSL compile error in ${label}: ${errs.map((e) => `L${e.lineNum}: ${e.message}`).join("; ")}`
          );
        }
      }
      return device.createComputePipelineAsync({
        label,
        layout: "auto",
        compute: { module, entryPoint: "main" }
      });
    };
    const [
      pRgbaConv,
      pFusedPwDw,
      pDwConv,
      pGemm,
      pGemmSmall,
      pSpatialPool,
      pLayerNorm,
      pMha,
      pConcat,
      pHeadGemm
    ] = await Promise.all([
      makePipeline("glr_rgba_conv3x3_s2", WGSL_RGBA_CONV3X3_S2_RELU),
      makePipeline("glr_fused_pw32_dw3x3_s2", WGSL_FUSED_PW32_DW3X3_S2),
      makePipeline("glr_dwconv3x3", WGSL_DWCONV3X3),
      makePipeline("glr_gemm_f16", WGSL_GEMM_F16),
      makePipeline("glr_gemm32_f16", WGSL_GEMM_32X32_F16),
      makePipeline("glr_spatial_pool", WGSL_SPATIAL_POOL),
      makePipeline("glr_layernorm_f16", WGSL_LAYERNORM_F16),
      makePipeline("glr_mha_f16", WGSL_MHA_F16),
      makePipeline("glr_concat_rows_f16", WGSL_CONCAT_ROWS_F16),
      makePipeline("glr_head_gemm_f32", WGSL_HEAD_GEMM_F32)
    ]);
    const hasEnoughWorkgroupMem = (device.limits?.maxComputeWorkgroupStorageSize ?? 16384) >= 12800;
    const canFuseStem = hasEnoughWorkgroupMem && plan.ops.length >= 3 && plan.ops[0].op === "rgba_conv3x3_s2_relu" && plan.ops[1].op === "gemm_f16" && plan.ops[2].op === "dwconv3x3" && Number(plan.ops[1].K) === 32 && Number(plan.ops[1].N) === 192 && Number(plan.ops[1].act) === 1 && !plan.ops[1].skip && plan.ops[1].b != null && Number(plan.ops[2].C) === 192 && Number(plan.ops[2].stride) === 2 && Number(plan.ops[2].padTop) === 0 && Number(plan.ops[2].padLeft) === 0 && Number(plan.ops[2].act) === 1 && plan.ops[1].in === plan.ops[0].out && plan.ops[2].in === plan.ops[1].out && typeof plan.ops[1].out === "number" && typeof plan.ops[2].out === "number" && plan.ops[1].out !== plan.ops[2].out;
    const weightsAlignedLen = Math.ceil(weightsBytes.byteLength / 4) * 4;
    const weightsBuf = makeBuffer({
      label: "glr_weights",
      size: weightsAlignedLen,
      usage: GPUBufferUsage.STORAGE | GPUBufferUsage.COPY_DST
    });
    device.queue.writeBuffer(
      weightsBuf,
      0,
      weightsBytes.buffer,
      weightsBytes.byteOffset,
      weightsBytes.byteLength
    );
    const fusedMidSlot = canFuseStem ? Number(plan.ops[1].out) : -1;
    const actBufs = plan.activationSlots.map((bytes, idx) => {
      const allocBytes = idx === fusedMidSlot ? Math.min(bytes, 8 * 1024 * 1024) : bytes;
      return makeBuffer({
        label: `glr_act_${idx}`,
        size: Math.max(64, Math.ceil(allocBytes / 16) * 16),
        usage: GPUBufferUsage.STORAGE
      });
    });
    const rgbaInTex = device.createTexture({
      label: "glr_rgba_in_tex",
      size: [plan.inputSize, plan.inputSize, 1],
      format: "rgba8unorm",
      usage: GPUTextureUsage.TEXTURE_BINDING | GPUTextureUsage.COPY_DST | GPUTextureUsage.RENDER_ATTACHMENT
    });
    created.push(rgbaInTex);
    const rgbaInView = rgbaInTex.createView();
    const rawCoordsBuf = makeBuffer({
      label: "glr_raw_coords",
      size: COORDS_BYTES,
      usage: GPUBufferUsage.STORAGE | GPUBufferUsage.COPY_SRC
    });
    const rawVarsBuf = makeBuffer({
      label: "glr_raw_vars",
      size: VARS_BYTES,
      usage: GPUBufferUsage.STORAGE | GPUBufferUsage.COPY_SRC
    });
    const readCoordsBuf = makeBuffer({
      label: "glr_read_coords",
      size: COORDS_BYTES,
      usage: GPUBufferUsage.MAP_READ | GPUBufferUsage.COPY_DST
    });
    const readVarsBuf = makeBuffer({
      label: "glr_read_vars",
      size: VARS_BYTES,
      usage: GPUBufferUsage.MAP_READ | GPUBufferUsage.COPY_DST
    });
    const dummyReadBuf = makeBuffer({
      label: "glr_dummy_read",
      size: 64,
      usage: GPUBufferUsage.STORAGE
    });
    const dummyWriteBuf = makeBuffer({
      label: "glr_dummy_write",
      size: 64,
      usage: GPUBufferUsage.STORAGE
    });
    const uniformStaging = new ArrayBuffer(plan.ops.length * UNIFORM_STRIDE);
    const u32View = new Uint32Array(uniformStaging);
    const f32View = new Float32Array(uniformStaging);
    const uniformsBuf = makeBuffer({
      label: "glr_uniforms",
      size: uniformStaging.byteLength,
      usage: GPUBufferUsage.UNIFORM | GPUBufferUsage.COPY_DST
    });
    const resolveSlotBuf = (ref) => {
      if (ref === "raw_coords") return rawCoordsBuf;
      if (ref === "raw_log_vars") return rawVarsBuf;
      if (typeof ref !== "number") {
        throw new Error(`Invalid buffer slot ref: ${String(ref)}`);
      }
      return actBufs[ref];
    };
    const weightBinding = (w) => ({
      buffer: weightsBuf,
      offset: w.offset,
      size: w.size
    });
    const dispatches = [];
    for (let i = 0; i < plan.ops.length; i++) {
      const op = plan.ops[i];
      const uOffBytes = i * UNIFORM_STRIDE;
      const uIdx = uOffBytes >>> 2;
      if (op.op === "rgba_conv3x3_s2_relu") {
        const outH = Number(op.outH);
        const outW = Number(op.outW);
        const cOut4 = Number(op.cOut) >>> 2;
        u32View[uIdx + 0] = Number(op.inH);
        u32View[uIdx + 1] = Number(op.inW);
        u32View[uIdx + 2] = outH;
        u32View[uIdx + 3] = outW;
        u32View[uIdx + 4] = cOut4;
        u32View[uIdx + 5] = Number(op.padTop);
        u32View[uIdx + 6] = Number(op.padLeft);
        u32View[uIdx + 7] = 0;
        const outSlot = canFuseStem && i === 0 ? fusedMidSlot : op.out;
        const bindGroup = device.createBindGroup({
          layout: pRgbaConv.getBindGroupLayout(0),
          entries: [
            { binding: 0, resource: { buffer: uniformsBuf, offset: uOffBytes, size: 32 } },
            { binding: 1, resource: rgbaInView },
            { binding: 2, resource: weightBinding(op.w) },
            { binding: 3, resource: weightBinding(op.b) },
            { binding: 4, resource: { buffer: resolveSlotBuf(outSlot) } }
          ]
        });
        dispatches.push({
          pipeline: pRgbaConv,
          bindGroup,
          wx: ceilDiv(outW, 8),
          wy: ceilDiv(outH, 8),
          wz: cOut4
        });
      } else if (canFuseStem && i === 1) {
        const op2 = plan.ops[2];
        const inH = Number(op2.inH);
        const inW = Number(op2.inW);
        const outH = Number(op2.outH);
        const outW = Number(op2.outW);
        const cOut4 = Number(op2.C) >>> 2;
        u32View[uIdx + 0] = inH;
        u32View[uIdx + 1] = inW;
        u32View[uIdx + 2] = outH;
        u32View[uIdx + 3] = outW;
        u32View[uIdx + 4] = cOut4;
        u32View[uIdx + 5] = 0;
        u32View[uIdx + 6] = 0;
        u32View[uIdx + 7] = 0;
        const bindGroup = device.createBindGroup({
          layout: pFusedPwDw.getBindGroupLayout(0),
          entries: [
            { binding: 0, resource: { buffer: uniformsBuf, offset: uOffBytes, size: 32 } },
            { binding: 1, resource: { buffer: resolveSlotBuf(fusedMidSlot) } },
            { binding: 2, resource: weightBinding(op.w) },
            { binding: 3, resource: weightBinding(op.b) },
            { binding: 4, resource: weightBinding(op2.w) },
            { binding: 5, resource: weightBinding(op2.b) },
            { binding: 6, resource: { buffer: resolveSlotBuf(op2.out) } }
          ]
        });
        dispatches.push({
          pipeline: pFusedPwDw,
          bindGroup,
          wx: ceilDiv(outW, 4),
          wy: ceilDiv(outH, 4),
          wz: ceilDiv(cOut4, 8)
        });
        i++;
      } else if (op.op === "dwconv3x3") {
        const outH = Number(op.outH);
        const outW = Number(op.outW);
        const c4 = Number(op.C) >>> 2;
        u32View[uIdx + 0] = Number(op.inH);
        u32View[uIdx + 1] = Number(op.inW);
        u32View[uIdx + 2] = outH;
        u32View[uIdx + 3] = outW;
        u32View[uIdx + 4] = c4;
        u32View[uIdx + 5] = Number(op.stride);
        u32View[uIdx + 6] = Number(op.padTop);
        u32View[uIdx + 7] = Number(op.padLeft);
        u32View[uIdx + 8] = Number(op.act);
        const bindGroup = device.createBindGroup({
          layout: pDwConv.getBindGroupLayout(0),
          entries: [
            { binding: 0, resource: { buffer: uniformsBuf, offset: uOffBytes, size: 48 } },
            { binding: 1, resource: { buffer: resolveSlotBuf(op.in) } },
            { binding: 2, resource: weightBinding(op.w) },
            { binding: 3, resource: weightBinding(op.b) },
            { binding: 4, resource: { buffer: resolveSlotBuf(op.out) } }
          ]
        });
        dispatches.push({
          pipeline: pDwConv,
          bindGroup,
          wx: ceilDiv(c4, 16),
          wy: ceilDiv(outW, 4),
          wz: outH
        });
      } else if (op.op === "gemm_f16") {
        const M = Number(op.M);
        const K = Number(op.K);
        const N = Number(op.N);
        const K4 = K >>> 2;
        const N4 = N >>> 2;
        const hasBias = op.b !== null && op.b !== void 0;
        const hasSkip = op.skip !== null && op.skip !== void 0;
        const flags = (hasBias ? 1 : 0) | (hasSkip ? 2 : 0);
        u32View[uIdx + 0] = M;
        u32View[uIdx + 1] = K;
        u32View[uIdx + 2] = N;
        u32View[uIdx + 3] = K4;
        u32View[uIdx + 4] = N4;
        u32View[uIdx + 5] = flags;
        u32View[uIdx + 6] = Number(op.act ?? 0);
        u32View[uIdx + 7] = 0;
        const useSmallTile = M <= 800;
        const gemmPipe = useSmallTile ? pGemmSmall : pGemm;
        const bindGroup = device.createBindGroup({
          layout: gemmPipe.getBindGroupLayout(0),
          entries: [
            { binding: 0, resource: { buffer: uniformsBuf, offset: uOffBytes, size: 32 } },
            { binding: 1, resource: { buffer: resolveSlotBuf(op.in) } },
            { binding: 2, resource: weightBinding(op.w) },
            {
              binding: 3,
              resource: hasBias ? weightBinding(op.b) : { buffer: dummyReadBuf }
            },
            {
              binding: 4,
              resource: hasSkip ? { buffer: resolveSlotBuf(op.skip) } : { buffer: dummyReadBuf }
            },
            { binding: 5, resource: { buffer: resolveSlotBuf(op.out) } }
          ]
        });
        dispatches.push({
          pipeline: gemmPipe,
          bindGroup,
          wx: useSmallTile ? ceilDiv(N4, 8) : ceilDiv(N4, 16),
          wy: useSmallTile ? ceilDiv(M, 32) : ceilDiv(M, 64),
          wz: 1
        });
      } else if (op.op === "spatial_pool_h" || op.op === "spatial_pool_w") {
        const isH = op.op === "spatial_pool_h";
        const c4 = Number(op.C) >>> 2;
        u32View[uIdx + 0] = isH ? 0 : 1;
        u32View[uIdx + 1] = isH ? Number(op.inH) : Number(op.outH);
        u32View[uIdx + 2] = Number(op.inW);
        u32View[uIdx + 3] = isH ? Number(op.outH) : Number(op.outW);
        u32View[uIdx + 4] = c4;
        const bindGroup = device.createBindGroup({
          layout: pSpatialPool.getBindGroupLayout(0),
          entries: [
            { binding: 0, resource: { buffer: uniformsBuf, offset: uOffBytes, size: 32 } },
            { binding: 1, resource: { buffer: resolveSlotBuf(op.in) } },
            { binding: 2, resource: weightBinding(op.w) },
            { binding: 3, resource: { buffer: resolveSlotBuf(op.out) } }
          ]
        });
        dispatches.push({
          pipeline: pSpatialPool,
          bindGroup,
          wx: Number(op.outH),
          wy: isH ? Number(op.inW) : Number(op.outW),
          wz: 1
        });
      } else if (op.op === "layernorm_f16") {
        const rows = Number(op.rows);
        const hasSkipAct = op.skip !== null && op.skip !== void 0;
        const hasSkipConst = op.skipConst !== null && op.skipConst !== void 0;
        const hasSkip = hasSkipAct || hasSkipConst;
        const hasBias = op.bias !== null && op.bias !== void 0;
        const hasSumOut = op.sumOut !== null && op.sumOut !== void 0;
        const flags = (hasSkip ? 1 : 0) | (hasBias ? 2 : 0) | (hasSumOut ? 4 : 0);
        u32View[uIdx + 0] = rows;
        u32View[uIdx + 1] = flags;
        f32View[uIdx + 2] = Number(op.eps ?? 1e-6);
        u32View[uIdx + 3] = 0;
        const skipRes = hasSkipAct ? { buffer: resolveSlotBuf(op.skip) } : hasSkipConst ? weightBinding(op.skipConst) : { buffer: dummyReadBuf };
        const bindGroup = device.createBindGroup({
          layout: pLayerNorm.getBindGroupLayout(0),
          entries: [
            { binding: 0, resource: { buffer: uniformsBuf, offset: uOffBytes, size: 16 } },
            { binding: 1, resource: { buffer: resolveSlotBuf(op.in) } },
            { binding: 2, resource: skipRes },
            {
              binding: 3,
              resource: hasBias ? weightBinding(op.bias) : { buffer: dummyReadBuf }
            },
            { binding: 4, resource: weightBinding(op.gamma) },
            { binding: 5, resource: weightBinding(op.beta) },
            { binding: 6, resource: { buffer: resolveSlotBuf(op.out) } },
            {
              binding: 7,
              resource: hasSumOut ? { buffer: resolveSlotBuf(op.sumOut) } : { buffer: dummyWriteBuf }
            }
          ]
        });
        dispatches.push({
          pipeline: pLayerNorm,
          bindGroup,
          wx: rows,
          wy: 1,
          wz: 1
        });
      } else if (op.op === "mha_f16") {
        const Sq = Number(op.Sq);
        const Sk = Number(op.Sk);
        const numHeads = Number(op.numHeads);
        const qkD4 = Number(op.qkHeadDim) >>> 2;
        const vD4 = Number(op.vHeadDim) >>> 2;
        const hasQBias = op.bias !== null && op.bias !== void 0;
        u32View[uIdx + 0] = Sq;
        u32View[uIdx + 1] = Sk;
        u32View[uIdx + 2] = numHeads;
        u32View[uIdx + 3] = qkD4;
        u32View[uIdx + 4] = vD4;
        u32View[uIdx + 5] = Number(op.qStride) >>> 2;
        u32View[uIdx + 6] = Number(op.qOffset) >>> 2;
        u32View[uIdx + 7] = Number(op.kStride) >>> 2;
        u32View[uIdx + 8] = Number(op.kOffset) >>> 2;
        u32View[uIdx + 9] = Number(op.vStride) >>> 2;
        u32View[uIdx + 10] = Number(op.vOffset) >>> 2;
        u32View[uIdx + 11] = hasQBias ? 1 : 0;
        const qRes = op.qConst !== null && op.qConst !== void 0 ? weightBinding(op.qConst) : { buffer: resolveSlotBuf(op.q) };
        const bindGroup = device.createBindGroup({
          layout: pMha.getBindGroupLayout(0),
          entries: [
            { binding: 0, resource: { buffer: uniformsBuf, offset: uOffBytes, size: 48 } },
            { binding: 1, resource: qRes },
            { binding: 2, resource: { buffer: resolveSlotBuf(op.k) } },
            { binding: 3, resource: { buffer: resolveSlotBuf(op.v) } },
            {
              binding: 4,
              resource: hasQBias ? weightBinding(op.bias) : { buffer: dummyReadBuf }
            },
            { binding: 5, resource: { buffer: resolveSlotBuf(op.out) } }
          ]
        });
        dispatches.push({
          pipeline: pMha,
          bindGroup,
          wx: ceilDiv(Sq, 4),
          wy: numHeads,
          wz: 1
        });
      } else if (op.op === "concat_rows_f16") {
        const rowsA = Number(op.rowsA);
        const rowsB = Number(op.rowsB);
        const dim4 = Number(op.dim) >>> 2;
        u32View[uIdx + 0] = rowsA;
        u32View[uIdx + 1] = rowsB;
        u32View[uIdx + 2] = dim4;
        u32View[uIdx + 3] = 0;
        const bindGroup = device.createBindGroup({
          layout: pConcat.getBindGroupLayout(0),
          entries: [
            { binding: 0, resource: { buffer: uniformsBuf, offset: uOffBytes, size: 16 } },
            { binding: 1, resource: { buffer: resolveSlotBuf(op.a) } },
            { binding: 2, resource: { buffer: resolveSlotBuf(op.b) } },
            { binding: 3, resource: { buffer: resolveSlotBuf(op.out) } }
          ]
        });
        dispatches.push({
          pipeline: pConcat,
          bindGroup,
          wx: rowsA + rowsB,
          wy: 1,
          wz: 1
        });
      } else if (op.op === "head_gemm_f32") {
        const M = Number(op.M);
        const K4 = Number(op.K) >>> 2;
        const N = Number(op.N);
        u32View[uIdx + 0] = M;
        u32View[uIdx + 1] = K4;
        u32View[uIdx + 2] = N;
        u32View[uIdx + 3] = op.accum ? 1 : 0;
        const bindGroup = device.createBindGroup({
          layout: pHeadGemm.getBindGroupLayout(0),
          entries: [
            { binding: 0, resource: { buffer: uniformsBuf, offset: uOffBytes, size: 16 } },
            { binding: 1, resource: { buffer: resolveSlotBuf(op.in) } },
            { binding: 2, resource: weightBinding(op.w) },
            { binding: 3, resource: weightBinding(op.b) },
            { binding: 4, resource: { buffer: resolveSlotBuf(op.out) } }
          ]
        });
        dispatches.push({
          pipeline: pHeadGemm,
          bindGroup,
          wx: ceilDiv(M, 64),
          wy: 1,
          wz: 1
        });
      } else {
        throw new Error(`Unsupported WGSL plan op: ${op.op}`);
      }
    }
    device.queue.writeBuffer(uniformsBuf, 0, uniformStaging);
    return new WgslGlrSession(
      device,
      ownsDevice,
      plan.inputSize,
      weightsBuf,
      uniformsBuf,
      actBufs,
      rgbaInTex,
      rawCoordsBuf,
      rawVarsBuf,
      readCoordsBuf,
      readVarsBuf,
      dummyReadBuf,
      dummyWriteBuf,
      dispatches
    );
  }
  /**
   * Zero-readback Canvas2D -> WebGPU texture upload (`copyExternalImageToTexture`)
   * followed by 1-pass compute graph execution. Eliminates CPU `getImageData` stalls completely.
   */
  runCanvasGpu(canvas) {
    const task = this.inFlight.then(() => this.runCanvasGpuImpl(canvas));
    this.inFlight = task.then(
      () => {
      },
      () => {
      }
    );
    return task;
  }
  /**
   * Raw RGBA Uint8ClampedArray fallback upload (`writeTexture`) + 1-pass compute execution.
   */
  runRgbaGpu(rgba) {
    const task = this.inFlight.then(() => this.runRgbaGpuImpl(rgba));
    this.inFlight = task.then(
      () => {
      },
      () => {
      }
    );
    return task;
  }
  copyExternalFailed = false;
  async runCanvasGpuImpl(canvas) {
    this.assertUsable();
    if (!this.copyExternalFailed) {
      try {
        this.device.queue.copyExternalImageToTexture(
          { source: canvas },
          { texture: this.rgbaInTex },
          [this.inputSize, this.inputSize]
        );
        return this.executePassAndReadback();
      } catch (err) {
        this.copyExternalFailed = true;
      }
    }
    const ctx = canvas.getContext("2d");
    if (!ctx) throw new Error("2D context unavailable for writeTexture fallback");
    const rgba = ctx.getImageData(0, 0, this.inputSize, this.inputSize).data;
    return this.runRgbaGpuImpl(rgba);
  }
  async runRgbaGpuImpl(rgba) {
    this.assertUsable();
    if (rgba.byteLength < this.rgbaBytes) {
      throw new Error(`RGBA buffer too small: ${rgba.byteLength} < ${this.rgbaBytes}`);
    }
    this.device.queue.writeTexture(
      { texture: this.rgbaInTex },
      rgba.buffer,
      { offset: rgba.byteOffset, bytesPerRow: this.inputSize * 4, rowsPerImage: this.inputSize },
      [this.inputSize, this.inputSize]
    );
    return this.executePassAndReadback();
  }
  async executePassAndReadback() {
    const enc = this.device.createCommandEncoder();
    const pass = enc.beginComputePass();
    let lastPipeline = null;
    const dispatches = this.dispatches;
    for (let i = 0; i < dispatches.length; i++) {
      const d = dispatches[i];
      if (d.pipeline !== lastPipeline) {
        pass.setPipeline(d.pipeline);
        lastPipeline = d.pipeline;
      }
      pass.setBindGroup(0, d.bindGroup);
      pass.dispatchWorkgroups(d.wx, d.wy, d.wz);
    }
    pass.end();
    enc.copyBufferToBuffer(this.rawCoordsBuf, 0, this.readCoordsBuf, 0, COORDS_BYTES);
    enc.copyBufferToBuffer(this.rawVarsBuf, 0, this.readVarsBuf, 0, VARS_BYTES);
    this.device.queue.submit([enc.finish()]);
    await Promise.all([
      this.readCoordsBuf.mapAsync(GPUMapMode.READ),
      this.readVarsBuf.mapAsync(GPUMapMode.READ)
    ]);
    try {
      const rawCoords = new Float32Array(this.readCoordsBuf.getMappedRange());
      const rawVars = new Float32Array(this.readVarsBuf.getMappedRange());
      decodeGlrRawOutputs(rawCoords, rawVars, this.outCoords, this.outVars);
    } finally {
      this.readCoordsBuf.unmap();
      this.readVarsBuf.unmap();
    }
    return { coords: this.outCoords, vars: this.outVars };
  }
  async dispose() {
    if (this.disposed) return;
    this.disposed = true;
    await this.inFlight;
    this.weightsBuf.destroy();
    this.uniformsBuf.destroy();
    for (const b of this.actBufs) b.destroy();
    this.rgbaInTex.destroy();
    this.rawCoordsBuf.destroy();
    this.rawVarsBuf.destroy();
    this.readCoordsBuf.destroy();
    this.readVarsBuf.destroy();
    this.dummyReadBuf.destroy();
    this.dummyWriteBuf.destroy();
    if (this.ownsDevice) {
      this.device.destroy();
    }
  }
}
export {
  WgslGlrSession
};
