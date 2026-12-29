import Foundation
import Testing
@testable import MiniGameWeb

@Test func readsOnlyPlainBoundedSpeechOptions() throws {
    let parameters: [String: Any] = ["text": "Seat four", "lang": "zh-CN", "gender": "male", "pitch": 1.1, "rate": 0.9]
    let request = try #require(GameSpeechRequest(parameters))
    #expect(request.language == "zh-cn")
    #expect(request.rank("zh_CN", gender: .male) == 12)
    #expect(request.rank("zh-TW", gender: .male) == 4)
    #expect(request.rank("zh-CN", gender: .female) == 8)
    #expect(request.rank("en-US", gender: .male) == nil)
    for (key, value) in [("rate", 0.1 as Any), ("pitch", true), ("gender", "custom"), ("lang", "file:///en"),
                         ("text", " "), ("text", String(repeating: "a", count: 513))] {
        var bad = parameters
        bad[key] = value
        #expect(GameSpeechRequest(bad) == nil)
    }
}
