#if DEBUG
import SwiftUI

/// Isolated UI acceptance surface, excluded from release builds.
struct ResponseRenderingFixture: View {
    @State private var latestRequested = false
    @State private var diagnostic = ""
    @State private var copied = ""
    @State private var mode = 0
    @State private var streaming = ""
    @State private var streamTask: Task<Void, Never>?
    private let richExample = #"""
    ## 对数求导

    比如 **函数** \(y=x^x\)。先取对数，再求导：

    \[
    \frac{y'}{y}=\ln x+1
    \]

    所以 $y'=x^x(\ln x+1)$。

    ### Quick reference

    | Function | Derivative | Description |
    | :--- | :---: | ---: |
    | $\ln x$ | $1/x$ | Natural logarithm |
    | $x^n$ | $nx^{n-1}$ | Constant exponent |

    - Take the logarithm.
      - Keep both sides equal.
    - Differentiate.
    - Multiply by the original function.

    > This method also helps with products and quotients.

    ```swift
    let derivative = pow(x, x) * (log(x) + 1)
    // Keep $ and \[literal\] unchanged in code.
    ```

    Read the [documentation](https://impo.ai). Budget example: $5 and $10.
    """#

    private var example: String {
        ProcessInfo.processInfo.arguments.contains("--typography-fixture") ? typographyExample : richExample
    }
    private let typographyExample = #"""
    ## Room to read

    Clear **word spacing** keeps English readable. 中文与 English 混排时，也要保留自然的间隔、标点和换行。

    - First point wraps over several lines, with enough room to follow every sentence comfortably.
    - Second point has a separate paragraph.

      A continued paragraph belongs to the same point and keeps its indentation.

      - Nested points keep a clear gap and align beneath their parent.
    - Third point returns to the outer list.

    ### Read the details

    > This quote has enough line spacing to stay readable when it wraps onto another line.
    >
    > A second paragraph stays separate.

    | Formula | Description |
    | --- | --- |
    | $\frac{1}{\sqrt{x+1}}$ | A tall fraction |
    | $x^2$ | A short expression |

    ```swift
    let first = "Readable code"
    let second = "Keeps its line spacing"
    print(first, second)
    ```

    Last paragraph after the table and code.
    """#

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                Picker("Example", selection: $mode) {
                    Text("Rich reply").tag(0)
                    Text("Streaming").tag(1)
                    Text("Long chat").tag(2)
                    Text("Long reply").tag(3)
                }.pickerStyle(.segmented).padding()
                ScrollViewReader { proxy in
                    ScrollView {
                        LazyVStack(alignment: .leading, spacing: 16) {
                            if mode == 0 { reply(example) }
                            if mode == 1 {
                                Button("Start streaming") { startStreaming() }.accessibilityIdentifier("response.fixture.stream")
                                if !streaming.isEmpty { reply(streaming) }
                            }
                            if mode == 3 {
                                reply((1...60).map { "Paragraph \($0). This rendered response stays selectable as you drag beyond the screen. More context makes every paragraph wrap to several lines." }.joined(separator: "\n\n"))
                            }
                            if mode == 2 {
                                ForEach(0..<100, id: \.self) { index in
                                    reply("## Answer \(index + 1)\n\nA readable response with **important details**, a short list, and some context.\n\n- First point\n- Second point\n\nEnd of answer \(index + 1).")
                                        .id(index)
                                }
                            }
                        }.padding(ConversationStyle.pageInset)
                    }.accessibilityIdentifier("response.fixture.scroll")
                    .onPreferenceChange(ConversationLayoutRevisionKey.self) { _ in
                        guard mode == 2, latestRequested else { return }
                        Task { @MainActor in
                            await Task.yield()
                            proxy.scrollTo(99, anchor: .bottom)
                        }
                    }
                    if mode == 2 {
                        Button("Latest answer") { latestRequested = true; proxy.scrollTo(99, anchor: .bottom) }
                            .padding().accessibilityIdentifier("response.fixture.latest")
                    }
                }
            }
            .safeAreaInset(edge: .bottom) {
                HStack {
                    Text("Selection").accessibilityIdentifier("response.fixture.selection").accessibilityValue(diagnostic)
                    Button("Inspect Copy") { copied = UIPasteboard.general.string ?? "" }
                        .accessibilityIdentifier("response.fixture.copy").accessibilityValue(copied)
                }.font(AppFont.meta).padding(8).background(InstantStyle.paper)
            }
            .onReceive(NotificationCenter.default.publisher(for: Notification.Name("ResponseTextSelectionDiagnostic"))) { note in
                diagnostic = note.object as? String ?? ""
            }
            .background(InstantStyle.paper)
            .navigationTitle("Response preview").navigationBarTitleDisplayMode(.inline)
        }
        .dynamicTypeSize(ProcessInfo.processInfo.arguments.contains("--large-response-type") ? .accessibility1 : .large)
        .onChange(of: mode) { _, _ in latestRequested = false }
        .onDisappear { streamTask?.cancel() }
    }

    private func reply(_ text: String) -> some View {
        AssistantMarkdown(text: text)
    }

    private func startStreaming() {
        streamTask?.cancel()
        streaming = "## Streaming response\n\nFirst paragraph is ready for selection."
        streamTask = Task { @MainActor in
            let parts = ["\n\nNext: ", #"\["#, #"\frac{1}{2}"#, #"\]"#, "\n\n| A | B |", "\n| --- | --- |", "\n| one | two |", "\n\nThe response is complete."]
            for part in parts {
                try? await Task.sleep(for: .seconds(1))
                guard !Task.isCancelled else { return }
                streaming += part
            }
        }
    }
}
#endif
