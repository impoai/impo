import XCTest
@testable import Instant

final class FileTypesTests: XCTestCase {
    private struct Contract: Decodable {
        struct Entry: Decodable {
            let id: String
            let color: String
            let icon: String
            let extensions: [String]?
            let mediaTypes: [String]?

            func fileType() throws -> FileType {
                let rgb = try XCTUnwrap(UInt32(color.dropFirst(), radix: 16), "Invalid color for \(id)")
                return FileType(id: id, color: rgb, icon: icon, extensions: extensions ?? [], mediaTypes: mediaTypes ?? [])
            }
        }

        let types: [Entry]
        let fallback: Entry
    }

    private struct Fixtures: Decodable {
        struct Example: Decodable {
            let name: String
            let mediaType: String
            let type: String
        }

        let cases: [Example]
    }

    func testFileTypesMatchSharedContractAndFixtures() throws {
        let contracts = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
            .appendingPathComponent("../../../contracts").standardizedFileURL
        let decoder = JSONDecoder()
        let contract = try decoder.decode(Contract.self, from: Data(contentsOf: contracts.appendingPathComponent("file-types.json")))
        XCTAssertEqual(FileType.types, try contract.types.map { try $0.fileType() })
        XCTAssertEqual(FileType.fallback, try contract.fallback.fileType())

        let fixtures = try decoder.decode(Fixtures.self, from: Data(contentsOf: contracts.appendingPathComponent("fixtures/file-types.json")))
        for fixture in fixtures.cases {
            XCTAssertEqual(FileType.lookup(name: fixture.name, mediaType: fixture.mediaType).id, fixture.type,
                           "\(fixture.name) (\(fixture.mediaType))")
        }
    }
}
