import AVFoundation
import Speech

enum RewindSpeech {
    static func handle(_ body: [String: Any]) async -> HTTPResponse {
        guard #available(macOS 26.0, *), SpeechTranscriber.isAvailable else {
            return HTTPResponse(status: 200, body: ["state": "unsupported"])
        }
        do {
            let operation = body["operation"] as? String
            if operation == "languages" {
                let locales = await SpeechTranscriber.supportedLocales
                let installed = await SpeechTranscriber.installedLocales
                return HTTPResponse(status: 200, body: [
                    "state": "ready",
                    "languages": locales.map { ["locale": $0.identifier(.bcp47), "installed": installed.contains($0)] as [String: Any] }
                ])
            }
            guard let name = body["locale"] as? String,
                  let locale = await SpeechTranscriber.supportedLocales.first(where: { $0.identifier(.bcp47) == name })
            else { return HTTPResponse(status: 200, body: ["state": "unsupported"]) }
            let module = SpeechTranscriber(locale: locale, preset: .transcription)
            if operation == "install", let request = try await AssetInventory.assetInstallationRequest(supporting: [module]) {
                try await request.downloadAndInstall()
            }
            guard await AssetInventory.status(forModules: [module]) == .installed else {
                return HTTPResponse(status: 200, body: ["state": "missing"])
            }
            if operation == "install" { return HTTPResponse(status: 200, body: ["state": "ready"]) }
            guard operation == "transcribe", let path = body["part"] as? String else { throw RewindFiles.Failure.invalid }
            let file = try AVAudioFile(forReading: RewindFiles.audio(path))
            let analyzer = SpeechAnalyzer(modules: [module])
            try await analyzer.start(inputAudioFile: file, finishAfterFile: true)
            var lines = [[String: Any]]()
            for try await result in module.results where result.isFinal {
                let text = String(result.text.characters).trimmingCharacters(in: .whitespacesAndNewlines)
                if text.isEmpty { continue }
                let start = result.range.start.seconds
                let end = result.range.end.seconds
                guard start.isFinite, end.isFinite, abs(start) < 3600, abs(end) < 3600 else { throw RewindFiles.Failure.invalid }
                lines.append(["startMs": Int(start * 1000), "endMs": Int(end * 1000), "text": text])
            }
            return HTTPResponse(status: 200, body: ["state": "ready", "lines": lines])
        } catch {
            return HTTPResponse(status: 200, body: ["state": "failed"])
        }
    }
}
