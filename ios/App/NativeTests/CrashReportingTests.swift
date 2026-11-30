import Foundation
import XCTest
@testable import Instant

@MainActor final class CrashReportingTests: XCTestCase {
    func testDebugHostRequiresExplicitDiagnosticOptIn() {
        XCTAssertEqual(CrashReporting.collectionEnabled, ProcessInfo.processInfo.arguments.contains("--firebase-diagnostics"))
    }

    func testNonfatalDiagnosticHasOnlyFixedValues() {
        let error = CrashReporting.sanitizedError(.integrationCheck)
        XCTAssertEqual(error.domain, "ai.impo.diagnostics")
        XCTAssertEqual(error.code, 1)
        XCTAssertEqual(error.userInfo.count, 1)
        XCTAssertEqual(error.localizedDescription, "integration_check")
    }
}
