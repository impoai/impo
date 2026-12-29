import Foundation
import Testing
@testable import InstantClient

private func message(_ json: String) throws -> GadgetLiveMessage {
    try JSONDecoder().decode(GadgetLiveMessage.self, from: Data(json.utf8))
}

private func fold(_ messages: [String]) throws -> GadgetLiveState {
    var state = GadgetLiveState()
    for json in messages { state.apply(try message(json), now: 1_000) }
    return state
}

@Test func liveSnapshotSeedsTheScreenAndTurnsBuildTheTranscript() throws {
    var state = try fold([
        #"{"type":"snapshot","live":{"by":"gadget","started_at":5,"model":"m"},"name":"Desk Buddy","phase":"listening","readings":{"battery":40},"transcript":[{"at":1,"who":"live","text":"Hello"}],"tools":[],"mic":false,"max_ms":1000}"#,
    ])
    #expect(state.name == "Desk Buddy")
    #expect(state.by == "gadget")
    #expect(state.phase == .listening)
    #expect(state.maxMs == 1000)
    #expect(state.mic == .free)
    #expect(state.transcript.map(\.text) == ["Hello"])
    for json in [#"{"type":"heard","text":"How much "}"#, #"{"type":"heard","text":"battery?"}"#, #"{"type":"phase","phase":"thinking"}"#,
                 #"{"type":"said","text":"About "}"#, #"{"type":"said","text":"forty percent."}"#, #"{"type":"turn"}"#] {
        state.apply(try message(json), now: 2_000)
    }
    #expect(state.transcript.map { [$0.who, $0.text] } == [["live", "Hello"], ["you", "How much battery?"], ["live", "About forty percent."]])
    #expect(state.heard.isEmpty && state.said.isEmpty)
    #expect(state.phase == .listening)
}

@Test func liveInterruptionKeepsWhatWasSaid() throws {
    let state = try fold([#"{"type":"said","text":"Let me tell you about"}"#, #"{"type":"interrupted"}"#, #"{"type":"turn"}"#])
    #expect(state.transcript.map(\.text) == ["Let me tell you about …"])
}

@Test func liveToolCardsUpdateInPlaceAndAgentResultsJoinTheTranscript() throws {
    let state = try fold([
        #"{"type":"tool","id":"a","lane":"gadget","name":"led.set","args":{"color":"red"},"state":"running"}"#,
        #"{"type":"tool","id":"b","lane":"agent","name":"execute","args":{"task":"remind me"},"state":"running"}"#,
        #"{"type":"tool","id":"b","lane":"agent","name":"execute","state":"running","text":"Adding"}"#,
        #"{"type":"tool","id":"a","lane":"gadget","name":"led.set","state":"done","text":"{\"color\":\"red\"}","ms":12}"#,
        #"{"type":"tool","id":"b","lane":"agent","name":"execute","state":"done","text":"Added to your calendar.","ms":4000}"#,
    ])
    #expect(state.tools.map { [$0.id, $0.state] } == [["a", "done"], ["b", "done"]])
    #expect(state.tools[1].task == "remind me")
    #expect(state.transcript.map { [$0.who, $0.text] } == [["agent", "Added to your calendar."]])
    #expect(state.runningTools(lane: "agent").isEmpty)
    let running = try fold([#"{"type":"tool","id":"c","lane":"agent","name":"execute","state":"running"}"#])
    #expect(running.runningTools(lane: "agent").count == 1)
}

@Test func liveReadingsEventsMicrophoneAndTheEnd() throws {
    var state = try fold([
        #"{"type":"stream","name":"battery","value":19}"#,
        #"{"type":"event","name":"battery_low","data":{"battery":19}}"#,
        #"{"type":"event","name":"button_pressed","data":{}}"#,
        #"{"type":"mic","yours":true,"free":false}"#,
        #"{"type":"latency","ms":812}"#,
        #"{"type":"typed","text":"bye"}"#,
        #"{"type":"live","on":false,"reason":"voice"}"#,
        #"{"type":"phase","phase":"listening"}"#,
    ])
    #expect(state.readings == ["battery": .number(19)])
    #expect(state.transcript.map { [$0.who, $0.text] } == [["gadget", "battery_low battery 19"], ["gadget", "button_pressed"], ["you", "bye"]])
    #expect(state.mic == .mine)
    #expect(state.latencyMs == 812)
    #expect(state.phase == .ended)
    #expect(state.endedReason == "voice")
    state.apply(try message(#"{"type":"mic","yours":false,"free":false}"#))
    #expect(state.mic == .taken)
    #expect(GadgetLiveState.endedLabel("voice") == "Ended by voice")
    #expect(GadgetLiveState.endedLabel("gadget_offline") == "The gadget went offline")
    #expect(GadgetLiveState.endedLabel("something_new") == "Ended: something new")
    #expect(GadgetLiveState.endedLabel(nil) == "Ended")
    #expect(GadgetLiveState.describe(.object(["c": .number(24.5), "charging": .bool(true)])) == "c 24.5, charging yes")
}

@Test func liveAudioFramesAndTicketsDecode() throws {
    let audio = try message(#"{"type":"audio","data":"AAAA"}"#)
    #expect(audio.data == "AAAA")
    let ticket = try JSONDecoder().decode(GadgetLiveTicket.self, from: Data(#"{"url":"wss://gadgets.example/v1/live","ticket":"t.1","nodeId":"desk","expiresIn":60,"live":null}"#.utf8))
    #expect(ticket.socketURL(client: "c1")?.absoluteString == "wss://gadgets.example/v1/live?ticket=t.1&client=c1")
    let gadget = try JSONDecoder().decode(Gadget.self, from: Data(#"{"pairingId":"p","nodeId":"n","name":"Desk","platform":null,"version":null,"online":true,"live":{"by":"app","startedAt":"2026-10-18T00:00:00Z","apps":1}}"#.utf8))
    #expect(gadget.live?.by == "app")
}
