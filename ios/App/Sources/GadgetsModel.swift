import Foundation
import InstantClient
import Observation

/// Shared account-owned device state for navigation, notifications and the sidebar.
@MainActor @Observable
final class GadgetsModel {
    private(set) var gadgets: [Gadget] = []
    private(set) var loaded = false
    private(set) var loading = false
    private(set) var changingID: String?
    var error: String?
    var mutationError: String?
    var selectedID: String?
    @ObservationIgnored private var scope: String?
    @ObservationIgnored private var request = UUID()
    @ObservationIgnored private var generation = UUID()

    var conversationIDs: Set<String> { Set(gadgets.compactMap { $0.conversation?.taskId }) }

    func configure(scope: String?) {
        guard self.scope != scope else { return }
        self.scope = scope; request = UUID(); generation = UUID()
        gadgets = []; loaded = false; loading = false; error = nil; mutationError = nil; selectedID = nil; changingID = nil
    }

    func refresh(using app: AppModel) async {
        configure(scope: app.listeningScope)
        guard changingID == nil else { return }
        guard let client = app.listeningClient() else { loaded = true; return }
        let owner = scope
        let token = UUID(); request = token; loading = true
        defer { if request == token { loading = false } }
        do {
            let values = try await client.gadgets()
            guard owner == app.listeningScope, token == request, !Task.isCancelled else { return }
            gadgets = values; loaded = true; error = nil
            if let selectedID, !values.contains(where: { $0.id == selectedID }) { self.selectedID = nil }
        } catch {
            guard owner == app.listeningScope, token == request, !Task.isCancelled else { return }
            self.error = "Couldn't refresh your gadgets. Check your connection and try again."
        }
    }

    func rename(_ gadget: Gadget, name: String, using app: AppModel) async -> Bool {
        let name = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard Self.validName(name) else {
            mutationError = "Use a name with 1–80 characters."
            return false
        }
        return await change(gadget, using: app) { client in
            let updated = try await client.renameGadget(pairingId: gadget.pairingId, name: name)
            return updated
        }
    }

    static func validName(_ input: String) -> Bool {
        let value = input.trimmingCharacters(in: .whitespacesAndNewlines)
        return !value.isEmpty && value.unicodeScalars.count <= 80
            && value.unicodeScalars.allSatisfy { $0.value > 0x1f && !(0x7f...0x9f).contains($0.value) }
    }

    func remove(_ gadget: Gadget, using app: AppModel) async -> Bool {
        await change(gadget, using: app) { client in
            try await client.removeGadget(pairingId: gadget.pairingId)
            return nil
        }
    }

    /// Serializes edits with refreshes so an earlier list response cannot undo an edit.
    private func change(_ gadget: Gadget, using app: AppModel, operation: (InstantClient) async throws -> Gadget?) async -> Bool {
        configure(scope: app.listeningScope)
        guard changingID == nil, gadgets.contains(where: { $0.id == gadget.id }), let client = app.listeningClient() else { return false }
        let owner = scope
        let epoch = generation
        request = UUID(); loading = false; changingID = gadget.id; mutationError = nil
        defer { if epoch == generation { changingID = nil } }
        do {
            let updated = try await operation(client)
            guard owner == app.listeningScope, epoch == generation, !Task.isCancelled else { return false }
            if let updated {
                guard updated.id == gadget.id, let index = gadgets.firstIndex(where: { $0.id == gadget.id }) else { return false }
                gadgets[index] = updated
            } else {
                gadgets.removeAll { $0.id == gadget.id }
                if selectedID == gadget.id { selectedID = nil }
            }
            return true
        } catch {
            guard owner == app.listeningScope, epoch == generation, !Task.isCancelled, !(error is CancellationError) else { return false }
            mutationError = "Couldn't update this gadget. Check your connection and try again."
            return false
        }
    }
}
