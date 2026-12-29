// Port of gnm-tracker GLR kernels, Copyright (c) 2026 Nyamkhuu Demberelsuren, MIT.
#include <metal_stdlib>
using namespace metal;

kernel void glrStem(texture2d<float, access::sample> frame [[texture(0)]],
                    device const half4 *w [[buffer(1)]], device const half4 *b [[buffer(2)]],
                    device half4 *out [[buffer(3)]], uint3 g [[thread_position_in_grid]]) {
    constexpr sampler linearSampler(coord::pixel, filter::linear, address::clamp_to_edge);
    float2 size(frame.get_width(),frame.get_height());
    float side = min(size.x, size.y);
    float4 v = float4(b[g.z]);
    for (uint i = 0; i < 9; ++i) {
        uint2 p = 2 * g.xy + uint2(i % 3, i / 3);
        if (any(p >= 448u)) continue;
        float2 uv = (size - side) * 0.5f + (float2(p) + 0.5f) * (side / 448.0f);
        float3 rgb = frame.sample(linearSampler, uv).rgb;
        float4 pixel = float4((rgb - float3(0.485f, 0.456f, 0.406f)) * float3(4.3668122f, 4.4642854f, 4.4444447f), 0);
        for (uint j = 0; j < 4; ++j) v[j] += dot(pixel, float4(w[(4 * g.z + j) * 9 + i]));
    }
    out[(g.y * 224 + g.x) * 8 + g.z] = half4(max(v,0.0f));
}

kernel void glrDepth(constant uint *p [[buffer(0)]], device const half4 *x [[buffer(1)]],
                     device const half4 *w [[buffer(2)]], device const half4 *b [[buffer(3)]],
                     device half4 *out [[buffer(4)]], uint3 g [[thread_position_in_grid]]) {
    uint c = g.x, stride = p[4], channels = p[3];
    int2 base = int2(g.yz * stride) - int2(p[6], p[5]);
    float4 acc = float4(b[c]);
    for (uint i = 0; i < 9; ++i) {
        int2 pos = base + int2(i % 3, i / 3);
        if (any(uint2(pos) >= uint2(p[1], p[0]))) continue;
        acc = fma(float4(x[(pos.y * p[1] + pos.x) * channels + c]), float4(w[i * channels + c]), acc);
    }
    out[(g.z * p[2] + g.y) * channels + c] = half4(max(acc, 0.0f));
}

kernel void glrProject(constant uint *p [[buffer(0)]], device const half4 *x [[buffer(1)]],
                       device const half4 *w [[buffer(2)]], device const half4 *bias [[buffer(3)]],
                       device const half4 *skip [[buffer(4)]], device half4 *out [[buffer(5)]],
                       uint2 g [[thread_position_in_grid]]) {
    uint rows = p[0], dim = p[1], cols = p[2], row = g.y * 4, col = g.x;
    float4 sum[4] = {};
    for (uint k = 0; k < dim; ++k) {
        uint start = k * 4 * cols + col;
        float4 w0 = float4(w[start]), w1 = float4(w[start+cols]), w2 = float4(w[start+2*cols]), w3 = float4(w[start+3*cols]);
        for (uint i = 0; i < 4; ++i) {
            float4 a = float4(x[min(row + i, rows - 1) * dim + k]);
            sum[i] = fma(a.x, w0, fma(a.y, w1, fma(a.z, w2, fma(a.w, w3, sum[i]))));
        }
    }
    for (uint i = 0; i < 4 && row + i < rows; ++i) {
        uint index = (row + i) * cols + col;
        float4 v = sum[i];
        if (p[3]) v += float4(bias[col]);
        if (p[4]) v += float4(skip[index]);
        if (p[5] == 1) v = max(v, 0.0f);
        if (p[5] == 2) v = 0.5f * v * (1.0f + tanh(clamp(0.7978845608f * (v + 0.044715f * v*v*v), -10.0f, 10.0f)));
        out[index] = half4(v);
    }
}

kernel void glrPool(constant uint *p [[buffer(0)]], device const half4 *x [[buffer(1)]],
                    device const half *w [[buffer(2)]], device half4 *out [[buffer(3)]],
                    uint3 g [[thread_position_in_grid]]) {
    float4 v = 0;
    for (uint k = 0; k < 28; ++k) {
        uint source = p[0] ? g.z * 28 + k : k * 28 + g.y;
        v = fma(float4(x[source * 64 + g.x]), float4(w[k * 10 + (p[0] ? g.y : g.z)]), v);
    }
    out[(g.z * (p[0] ? 10 : 28) + g.y) * 64 + g.x] = half4(v);
}

kernel void glrNorm(constant uint *p [[buffer(0)]], device const half4 *x [[buffer(1)]],
                    device const half4 *skip [[buffer(2)]], device const half4 *bias [[buffer(3)]],
                    device const half4 *gamma [[buffer(4)]], device const half4 *beta [[buffer(5)]],
                    device half4 *out [[buffer(6)]], device half4 *sum [[buffer(7)]],
                    uint tid [[thread_index_in_threadgroup]], uint3 group [[threadgroup_position_in_grid]]) {
    threadgroup float2 scratch[64];
    uint i = group.x * 64 + tid;
    float4 v = float4(x[i]);
    if (p[0]) v += float4(skip[i]);
    if (p[1]) v += float4(bias[tid]);
    if (p[2]) sum[i] = half4(v);
    scratch[tid] = float2(dot(v, float4(1)), dot(v,v));
    threadgroup_barrier(mem_flags::mem_threadgroup);
    for (uint k = 32; k > 0; k >>= 1) {
        if (tid < k) scratch[tid] += scratch[tid+k];
        threadgroup_barrier(mem_flags::mem_threadgroup);
    }
    float2 moments = scratch[0] / 256.0f;
    float inv = rsqrt(max(0.0f, moments.y - moments.x * moments.x) + 1e-6f);
    out[i] = half4((v - moments.x) * inv * float4(gamma[tid]) + float4(beta[tid]));
}

kernel void glrAttention(constant uint *p [[buffer(0)]], device const half4 *query [[buffer(1)]],
                         device const half4 *key [[buffer(2)]], device const half4 *value [[buffer(3)]],
                         device const half4 *bias [[buffer(4)]], device half4 *out [[buffer(5)]],
                         uint tid [[thread_index_in_threadgroup]], uint3 group [[threadgroup_position_in_grid]]) {
    threadgroup float scratch[128];
    threadgroup float probabilities[128];
    uint row = group.x, head = group.y, count = p[0], qDim = p[2], vDim = p[3];
    float score = -1e30f;
    if (tid < count) {
        score = 0;
        for (uint j = 0; j < qDim; ++j) {
            uint idx = head * qDim + j;
            float4 q = float4(query[row * p[4] + p[5] + idx]);
            if (p[10]) q += float4(bias[idx]);
            score += dot(q, float4(key[tid * p[6] + p[7] + idx]));
        }
    }
    scratch[tid] = score;
    threadgroup_barrier(mem_flags::mem_threadgroup);
    for (uint k = 64; k > 0; k >>= 1) {
        if (tid < k) scratch[tid] = max(scratch[tid], scratch[tid+k]);
        threadgroup_barrier(mem_flags::mem_threadgroup);
    }
    float e = tid < count ? exp(score - scratch[0]) : 0;
    threadgroup_barrier(mem_flags::mem_threadgroup);
    scratch[tid] = e;
    threadgroup_barrier(mem_flags::mem_threadgroup);
    for (uint k = 64; k > 0; k >>= 1) {
        if (tid < k) scratch[tid] += scratch[tid+k];
        threadgroup_barrier(mem_flags::mem_threadgroup);
    }
    probabilities[tid] = e / max(scratch[0], 1e-20f);
    threadgroup_barrier(mem_flags::mem_threadgroup);
    if (tid < vDim) {
        float4 v = 0;
        for (uint k = 0; k < count; ++k)
            v = fma(float4(probabilities[k]), float4(value[k * p[8] + p[9] + head * vDim + tid]), v);
        out[(row * p[1] + head) * vDim + tid] = half4(v);
    }
}

kernel void glrConcat(constant uint *p [[buffer(0)]], device const half4 *a [[buffer(1)]],
                      device const half4 *b [[buffer(2)]], device half4 *out [[buffer(3)]],
                      uint i [[thread_position_in_grid]]) {
    out[i] = i < p[0] ? a[i] : b[i-p[0]];
}

kernel void glrHead(constant uint *p [[buffer(0)]], device const half4 *x [[buffer(1)]],
                    device const float *w [[buffer(2)]], device const float *bias [[buffer(3)]],
                    device float *out [[buffer(4)]], uint2 g [[thread_position_in_grid]]) {
    float v = bias[g.y];
    for (uint k = 0; k < 64; ++k) {
        float4 a = float4(x[g.x * 64 + k]);
        for (uint j = 0; j < 4; ++j) v += a[j] * w[(k * 4 + j) * p[0] + g.y];
    }
    uint i = g.x * p[0] + g.y;
    out[i] = p[1] ? out[i] + v : v;
}
