import XCTest
@testable import Instant

/// New and existing watch-face links keep their bounded recording durations.
final class EchoDeepLinkTests: XCTestCase {
    func testOnlyKnownLengthsStartASession() {
        for hours in [1, 2, 3, 8] {
            let url = EchoDeepLink.start(hours: hours)
            XCTAssertEqual(url.absoluteString, "impo://rewind/start?hours=\(hours)")
            XCTAssertEqual(EchoDeepLink.hours(from: url), hours)
            XCTAssertEqual(EchoDeepLink.hours(from: URL(string: "impo://echo/start?hours=\(hours)")!), hours)
        }
        for raw in ["impo://rewind/start?hours=4", "impo://rewind/stop?hours=1", "impo://echo/start?hours=4", "impo://echo/start", "impo://echo/stop?hours=1", "https://impo.ai/echo/start?hours=1", "impo://other/start?hours=1", "impo://echo/start?hours=one"] {
            XCTAssertNil(EchoDeepLink.hours(from: URL(string: raw)!), raw)
        }
    }
}
