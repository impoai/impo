import Foundation
import Testing
@testable import InstantClient

private func conversationMessage(role: String, parts: String) throws -> ConversationMessage {
    let json = #"{"id":"m","role":"\#(role)","sequence":1,"text":"","status":"completed","parts":\#(parts)}"#
    return try JSONDecoder().decode(ConversationMessage.self, from: Data(json.utf8))
}

@Test func callPartDecodesOnUserMessagesOnly() throws {
    let part = #"[{"type":"data-impo-call","data":{"startedAt":"2026-10-25T08:00:00Z","endedAt":"2026-10-25T08:04:10Z","transcript":[{"who":"person","text":"Remind me at six."},{"who":"agent","text":"Done, six o'clock."},{"who":"gadget","text":"skipped"}]}}]"#
    let user = try conversationMessage(role: "user", parts: part)
    #expect(user.call == CallRecord(startedAt: "2026-10-25T08:00:00Z", endedAt: "2026-10-25T08:04:10Z", transcript: [
        CallTranscriptLine(fromAgent: false, text: "Remind me at six."), CallTranscriptLine(fromAgent: true, text: "Done, six o'clock."),
    ]))
    #expect(user.gadget == nil)
    #expect(try conversationMessage(role: "assistant", parts: part).call == nil)
    #expect(try conversationMessage(role: "user", parts: #"[{"type":"data-impo-call","data":{"startedAt":"2026-10-25T08:00:00Z"}}]"#).call == nil)
    #expect(try conversationMessage(role: "user", parts: "[]").call == nil)
}

@Test func callTicketBuildsTheSocketURL() throws {
    let ticket = try JSONDecoder().decode(CallTicket.self, from: Data(#"{"url":"wss://gadgets.impo.ai/v1/live","ticket":"t+1","expiresIn":60,"call":{"startedAt":"2026-10-25T08:00:00Z","apps":1}}"#.utf8))
    #expect(ticket.socketURL(client: "c1")?.absoluteString == "wss://gadgets.impo.ai/v1/live?ticket=t+1&client=c1")
    #expect(ticket.call?.apps == 1)
    let fresh = try JSONDecoder().decode(CallTicket.self, from: Data(#"{"url":"wss://g/v1/live","ticket":"t","expiresIn":60,"call":null}"#.utf8))
    #expect(fresh.call == nil)
}

@Test func callSocketFoldsWithoutGadgetFields() throws {
    var state = GadgetLiveState()
    for json in [
        #"{"type":"snapshot","live":{"by":"app","started_at":5,"model":"m"},"name":"Robin","phase":"listening","transcript":[],"tools":[],"mic":true,"max_ms":900000}"#,
        #"{"type":"heard","text":"What's on today?"}"#,
        #"{"type":"tool","id":"c1","lane":"agent","name":"execute","args":{"task":"Read today's calendar"},"state":"running"}"#,
        #"{"type":"said","text":"Let me check."}"#, #"{"type":"turn"}"#,
        #"{"type":"tool","id":"c1","lane":"agent","state":"done","text":"Two meetings.","ms":4200}"#,
        #"{"type":"live","on":false,"reason":"voice"}"#,
    ] { state.apply(try JSONDecoder().decode(GadgetLiveMessage.self, from: Data(json.utf8)), now: 1_000) }
    #expect(state.name == "Robin")
    #expect(state.readings.isEmpty)
    #expect(state.mic == .mine)
    #expect(state.transcript.map(\.who) == ["you", "live", "agent"])
    #expect(state.tools.first?.task == "Read today's calendar")
    #expect(state.phase == .ended)
    #expect(GadgetLiveState.callEndedLabel(state.endedReason) == "Ended by voice")
    #expect(GadgetLiveState.callEndedLabel("brain_lost") == "Calls are unavailable right now")
    #expect(GadgetLiveState.callEndedLabel(nil) == "Call ended")
}

@Test func callEntryRequiresAnExistingConversationAndRetainsItsTask() {
    #expect(ConversationCallTarget.page(mainChat: true, name: "Momo")?.taskId == nil)
    #expect(ConversationCallTarget.page(mainChat: true, name: "Momo") != nil)
    for name in ["Task", "Branch", "Trigger run", "Desk Buddy"] {
        let target = ConversationCallTarget.page(taskId: "task-1", name: name)
        #expect(target?.taskId == "task-1")
        #expect(target?.name == name)
    }
    #expect(ConversationCallTarget.page(name: "New task") == nil)
    #expect(ConversationCallTarget.page(name: "Unconnected gadget") == nil)
    #expect(ConversationCallTarget.page(mainChat: true, name: "Family", family: true) == nil)
    #expect(ConversationCallTarget.page(taskId: "task-1", name: "Family task", family: true) == nil)
}
