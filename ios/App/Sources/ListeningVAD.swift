import Foundation
import OnnxRuntimeBindings

enum ListeningVADError: Error {
    case missingModel, invalidAudio, invalidPrediction
}

/// Silero's official ONNX input contract: 512 new 16 kHz samples plus 64
/// context samples, recurrent state [2,1,128], and an int64 sample rate.
/// Microsoft provides the Objective-C bridge to its C++ inference runtime.
final class SileroEngine {
    private let environment: ORTEnv
    private let session: ORTSession
    private var state = [Float](repeating: 0, count: 256)
    private var context = [Float](repeating: 0, count: 64)

    init() throws {
        guard let model = Bundle.main.url(forResource: "silero_vad", withExtension: "onnx") else { throw ListeningVADError.missingModel }
        environment = try ORTEnv(loggingLevel: .error)
        let options = try ORTSessionOptions()
        try options.setIntraOpNumThreads(1)
        try options.setGraphOptimizationLevel(.all)
        try options.addConfigEntry(withKey: "session.intra_op.allow_spinning", value: "0")
        session = try ORTSession(env: environment, modelPath: model.path, sessionOptions: options)
    }

    func predict(samples: UnsafePointer<Float>, count: Int) throws -> Float {
        var input = context + Array(UnsafeBufferPointer(start: samples, count: count))
        input += [Float](repeating: 0, count: 512 - count)
        let inputTensor = try tensor(input, shape: [1, 576])
        let stateTensor = try tensor(state, shape: [2, 1, 128])
        var rate: Int64 = 16_000
        let rateData = NSMutableData(bytes: &rate, length: MemoryLayout<Int64>.size)
        let rateTensor = try ORTValue(tensorData: rateData, elementType: .int64, shape: [1])
        let outputs = try session.run(withInputs: ["input": inputTensor, "state": stateTensor, "sr": rateTensor],
                                      outputNames: ["output", "stateN"], runOptions: nil)
        guard let output = outputs["output"], let nextState = outputs["stateN"] else { throw ListeningVADError.invalidPrediction }
        // Copy before ORTValue releases the memory it owns.
        let probabilityData = try output.tensorData() as Data
        let stateData = try nextState.tensorData() as Data
        guard probabilityData.count == 4, stateData.count == 256 * 4 else { throw ListeningVADError.invalidPrediction }
        let probability = probabilityData.withUnsafeBytes { $0.loadUnaligned(as: Float.self) }
        guard probability.isFinite, (0...1).contains(probability) else { throw ListeningVADError.invalidPrediction }
        state = stateData.withUnsafeBytes { bytes in (0..<256).map { bytes.loadUnaligned(fromByteOffset: $0 * 4, as: Float.self) } }
        context = Array(input.suffix(64))
        return probability
    }

    private func tensor(_ samples: [Float], shape: [NSNumber]) throws -> ORTValue {
        let data = samples.withUnsafeBytes { NSMutableData(bytes: $0.baseAddress!, length: $0.count) }
        return try ORTValue(tensorData: data, elementType: .float, shape: shape)
    }
}
