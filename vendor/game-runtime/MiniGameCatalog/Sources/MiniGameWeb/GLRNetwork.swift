#if os(iOS)
import CoreVideo
import Foundation
import Metal

final class GLRNetwork {
    private struct Step {
        let pipeline: any MTLComputePipelineState
        let buffers: [(any MTLBuffer, Int)]
        let parameters: [UInt32]
        let grid: MTLSize
        let group: MTLSize
    }

    private let queue: any MTLCommandQueue
    private let textures: CVMetalTextureCache
    private let xy: any MTLBuffer
    private let variance: any MTLBuffer
    private let steps: [Step]
    private let fit: GNMFit

    init(_ model: GNMMaterial, action: String) throws {
        guard let device = MTLCreateSystemDefaultDevice(), let queue = device.makeCommandQueue(),
              let graph = try JSONSerialization.jsonObject(with: model.graph) as? [String: Any],
              graph["inputSize"] as? Int == 448, graph["numLandmarks"] as? Int == 729,
              graph["weightsBytes"] as? Int == model.weights.count,
              let sizes = graph["activationSlots"] as? [Int], let ops = graph["ops"] as? [[String: Any]],
              let weights = model.weights.withUnsafeBytes({ raw in
                  device.makeBuffer(bytes: raw.baseAddress!, length: raw.count, options: .storageModeShared)
              }) else { throw GNMError.unavailable }
        let library = try device.makeDefaultLibrary(bundle: .module)
        var textures: CVMetalTextureCache?
        guard CVMetalTextureCacheCreate(nil, nil, device, nil, &textures) == kCVReturnSuccess,
              let textures else { throw GNMError.unavailable }
        func allocate(_ size: Int, _ options: MTLResourceOptions) throws -> any MTLBuffer {
            guard let buffer = device.makeBuffer(length: size, options: options) else { throw GNMError.unavailable }
            return buffer
        }
        let slots = try sizes.map { try allocate($0, .storageModePrivate) }
        let xy = try allocate(729 * 8, .storageModeShared)
        let variance = try allocate(729 * 4, .storageModeShared)
        let placeholder = try allocate(16, .storageModePrivate)
        var pipelines = [String: any MTLComputePipelineState]()
        var steps = [Step]()
        for op in ops {
            func n(_ name: String) -> Int { op[name] as? Int ?? 0 }
            func has(_ name: String) -> Bool { op[name] != nil && !(op[name] is NSNull) }
            func bind(_ name: String) throws -> (any MTLBuffer, Int) {
                if let index = op[name] as? Int, slots.indices.contains(index) { return (slots[index], 0) }
                if let spec = op[name] as? [String: Any], let offset = spec["offset"] as? Int,
                   let size = spec["size"] as? Int, offset >= 0, size > 0, offset + size <= weights.length {
                    return (weights, offset)
                }
                if let output = op[name] as? String {
                    if output == "raw_coords" { return (xy, 0) }
                    if output == "raw_log_vars" { return (variance, 0) }
                }
                if !has(name) { return (placeholder, 0) }
                throw GNMError.unavailable
            }
            func add(_ name: String, _ args: [String], _ constants: [Int], _ x: Int, _ y: Int = 1, _ z: Int = 1,
                     tile: Int = 64) throws {
                if pipelines[name] == nil {
                    guard let kernel = library.makeFunction(name: name) else { throw GNMError.unavailable }
                    pipelines[name] = try device.makeComputePipelineState(function: kernel)
                }
                guard let shader = pipelines[name], shader.maxTotalThreadsPerThreadgroup >= tile,
                      min(x,y,z) > 0 else { throw GNMError.unavailable }
                steps.append(Step(pipeline: shader, buffers: try args.map(bind), parameters: constants.map(UInt32.init),
                                  grid: MTLSize(width: x, height: y, depth: z),
                                  group: MTLSize(width: tile, height: 1, depth: 1)))
            }
            switch op["op"] as? String {
            case "rgba_conv3x3_s2_relu":
                try add("glrStem", ["w","b","out"], [], 224,224,8)
            case "dwconv3x3":
                try add("glrDepth", ["in","w","b","out"],
                        [n("inH"),n("inW"),n("outW"),n("C")/4,n("stride"),n("padTop"),n("padLeft")],
                        n("C")/4,n("outW"),n("outH"))
            case "gemm_f16":
                try add("glrProject", ["in","w","b","skip","out"],
                        [n("M"),n("K")/4,n("N")/4,has("b") ? 1:0,has("skip") ? 1:0,n("act")],
                        n("N")/4,(n("M")+3)/4)
            case "spatial_pool_h","spatial_pool_w":
                let width = op["op"] as? String == "spatial_pool_w"
                try add("glrPool", ["in","w","out"], [width ? 1:0],64,width ? 10:28,10)
            case "layernorm_f16":
                let skip = has("skipConst") ? "skipConst" : "skip"
                try add("glrNorm", ["in",skip,"bias","gamma","beta","out","sumOut"],
                        [has(skip) ? 1:0,has("bias") ? 1:0,has("sumOut") ? 1:0],n("rows")*64)
            case "mha_f16":
                guard n("Sk") <= 128 else { throw GNMError.unavailable }
                try add("glrAttention", [has("qConst") ? "qConst":"q","k","v","bias","out"],
                        [n("Sk"),n("numHeads"),n("qkHeadDim")/4,n("vHeadDim")/4,
                         n("qStride")/4,n("qOffset")/4,n("kStride")/4,n("kOffset")/4,
                         n("vStride")/4,n("vOffset")/4,has("bias") ? 1:0],
                        n("Sq")*128,n("numHeads"),tile:128)
            case "concat_rows_f16":
                try add("glrConcat", ["a","b","out"], [n("rowsA")*64],(n("rowsA")+n("rowsB"))*64)
            case "head_gemm_f32":
                try add("glrHead", ["in","w","b","out"], [n("N"),op["accum"] as? Bool == true ? 1:0],729,n("N"))
            default: throw GNMError.unavailable
            }
        }
        self.queue = queue
        self.textures = textures
        self.xy = xy
        self.variance = variance
        self.steps = steps
        fit = GNMFit(model.basis, action: action)
    }

    func read(_ frame: CVPixelBuffer) throws -> Double? {
        var ref: CVMetalTexture?
        guard CVMetalTextureCacheCreateTextureFromImage(nil, textures, frame, nil, .bgra8Unorm,
            CVPixelBufferGetWidth(frame), CVPixelBufferGetHeight(frame), 0, &ref) == kCVReturnSuccess,
            let ref, let texture = CVMetalTextureGetTexture(ref),
            let buffer = queue.makeCommandBuffer(), let encoder = buffer.makeComputeCommandEncoder()
        else { throw GNMError.unavailable }
        encoder.setTexture(texture, index: 0)
        for step in steps {
            encoder.setComputePipelineState(step.pipeline)
            if !step.parameters.isEmpty {
                step.parameters.withUnsafeBytes { encoder.setBytes($0.baseAddress!, length: $0.count, index: 0) }
            }
            for (i, item) in step.buffers.enumerated() {
                encoder.setBuffer(item.0, offset: item.1, index: i + 1)
            }
            encoder.dispatchThreads(step.grid, threadsPerThreadgroup: step.group)
        }
        encoder.endEncoding()
        buffer.commit()
        withExtendedLifetime(ref) { buffer.waitUntilCompleted() }
        defer {
            memset(xy.contents(), 0, xy.length)
            memset(variance.contents(), 0, variance.length)
            CVMetalTextureCacheFlush(textures, 0)
        }
        guard buffer.status == .completed else { throw GNMError.unavailable }
        return fit.read(xy.contents().assumingMemoryBound(to: Float.self), variance.contents().assumingMemoryBound(to: Float.self))
    }
}
#endif
