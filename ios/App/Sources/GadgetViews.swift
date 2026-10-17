import SwiftUI
import InstantClient

/// A primary destination: the conversation belongs to the gadget's own space.
struct GadgetsView: View {
    @Environment(AppModel.self) private var app
    @Environment(GadgetsModel.self) private var store
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    var isTab = false
    @State private var setup: GadgetSetupModel?

    var body: some View {
        ZStack {
            if let gadget = store.gadgets.first(where: { $0.id == store.selectedID }), setup == nil {
                GadgetDetailView(gadget: gadget) { store.selectedID = nil }.id(gadget.id)
            } else {
                VStack(alignment: .leading, spacing: 0) {
                    TopBar(title: setup == nil ? "Gadgets" : "Set up a gadget",
                           onBack: setup != nil || !isTab ? { if setup != nil { endSetup() } else { dismiss() } } : nil) {
                        if setup == nil {
                            CircleButton(symbol: "plus", label: "Set up a gadget", action: beginSetup)
                                .disabled(app.listeningClient() == nil).accessibilityIdentifier("gadgets.add")
                        }
                    }
                    ScrollView {
                        if let setup { GadgetSetupView(setup: setup, onDone: endSetup).padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s3).padding(.bottom, AppSpace.s6) }
                        else { list.padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s3).padding(.bottom, AppSpace.s6) }
                    }.scrollIndicators(.hidden).refreshable { await store.refresh(using: app) }
                }
            }
        }
        .background(InstantStyle.paper)
        .foregroundStyle(InstantStyle.ink).tint(InstantStyle.forest)
        .task(id: app.listeningScope) {
            store.configure(scope: app.listeningScope)
            while !Task.isCancelled {
                if phase == .active { await store.refresh(using: app) }
                do { try await Task.sleep(for: .seconds(10)) } catch { return }
            }
        }
        .onChange(of: phase) { _, phase in if phase == .active { Task { await store.refresh(using: app) } } }
        .onDisappear { setup?.stop(); setup = nil }
    }

    private var list: some View {
        VStack(alignment: .leading, spacing: AppSpace.s5) {
            PageHeading(eyebrow: "Gadgets", title: "A space for each gadget.",
                        subtitle: "Keep its conversation, connection and capabilities together.")
            if let error = store.error {
                VStack(alignment: .leading, spacing: AppSpace.s3) {
                    StatusLine(text: error, tone: .attention)
                    Button("Try again") { Task { await store.refresh(using: app) } }.buttonStyle(SecondaryButtonStyle()).fixedSize()
                }.padding(AppSpace.s5).frame(maxWidth: .infinity, alignment: .leading).paperSurface()
                    .accessibilityIdentifier("gadgets.error")
            }
            if !store.loaded && store.error == nil {
                ProgressView("Loading gadgets…").accessibilityIdentifier("gadgets.loading")
            } else if store.loaded && store.gadgets.isEmpty && store.error == nil {
                // Hardware has not launched: the tab introduces it and the Pro offer instead of showing an empty list (contracts/subscriptions.md, The gadget offer).
                // The identifier sits on the headline: on a container it would replace every child's own identifier.
                GadgetsIntroduction(signedIn: app.listeningClient() != nil, setUp: beginSetup)
            }
            LazyVStack(spacing: 0) {
                ForEach(store.gadgets) { gadget in
                    Button { store.selectedID = gadget.id } label: {
                        HStack(spacing: AppSpace.s3) {
                            ImpoIcon("waypoints", size: 19)
                                .foregroundStyle(InstantStyle.icon)
                                .frame(width: 24).accessibilityHidden(true)
                            VStack(alignment: .leading, spacing: 3) {
                                Text(gadget.name).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                                GadgetConnectionStatus(gadget: gadget, stale: store.error != nil)
                                Text("\(gadget.originLabel) · Conversation & device").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                            }
                            Spacer(minLength: 4)
                            ImpoIcon("chevron.right", size: 14).foregroundStyle(InstantStyle.icon).accessibilityHidden(true)
                        }.frame(maxWidth: .infinity, minHeight: 64, alignment: .leading)
                            .padding(AppSpace.s3).contentShape(Rectangle())
                    }.buttonStyle(RowPressStyle()).accessibilityIdentifier("gadget.row.\(gadget.id)")
                }
            }
        }
    }

    private func beginSetup() {
        guard let client = app.listeningClient() else { return }
        let next = GadgetSetupModel(client: client); setup = next; next.start()
    }

    private func endSetup() {
        setup?.stop(); setup = nil
        Task { await store.refresh(using: app) }
    }
}

/// The homepage hero, in the app: the four hardware concepts floating over ivory, then the one offer.
/// It is the Gadgets tab until the account has a gadget.
struct GadgetsIntroduction: View {
    @Environment(AppModel.self) private var app
    let signedIn: Bool
    let setUp: () -> Void
    @State private var floating = false
    private static let stageGlow = Color(uiColor: UIColor { traits in
        traits.userInterfaceStyle == .dark ? UIColor(red: 0x45 / 255, green: 0x5B / 255, blue: 0x3B / 255, alpha: 0x50 / 255)
            : UIColor(red: 0xB6 / 255, green: 0xC3 / 255, blue: 0xA7 / 255, alpha: 0x51 / 255)
    })

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s5) {
            stage
            VStack(alignment: .leading, spacing: AppSpace.s3) {
                Text("A proactive agent, always around you.").font(AppFont.h2).accessibilityIdentifier("gadgets.empty")
                Text("Impo gadgets are small companions that listen, see and speak for your agent at home and on the go. They are on their way; the first ones are planned for the end of the year.")
                    .font(AppFont.body).foregroundStyle(InstantStyle.muted)
            }
            offer
            if signedIn {
                Button(action: setUp) { ImpoLabel("Already have a gadget? Set it up", icon: "plus") }
                    .buttonStyle(TextButtonStyle())
                    .accessibilityIdentifier("gadgets.setup")
            }
        }.padding(.top, AppSpace.s2)
    }

    private var stage: some View {
        ZStack {
            // The mockup's gadget stage: a soft sage pool under the concepts, no card.
            EllipticalGradient(colors: [Self.stageGlow, .clear], center: UnitPoint(x: 0.5, y: 0.7), startRadiusFraction: 0, endRadiusFraction: 0.64)
            concept("GadgetSpeaker", width: 0.46, x: -0.26, y: 0.10, tilt: -4, delay: 0)
            concept("GadgetRobot", width: 0.40, x: 0.24, y: -0.16, tilt: 6, delay: 0.3)
            concept("GadgetPendant", width: 0.30, x: -0.30, y: -0.30, tilt: -10, delay: 0.6)
            concept("GadgetCamera", width: 0.30, x: 0.30, y: 0.30, tilt: 8, delay: 0.9)
        }
        .frame(maxWidth: .infinity).aspectRatio(1.1, contentMode: .fit)
        .onAppear { withAnimation(.easeInOut(duration: 3.2).repeatForever(autoreverses: true)) { floating = true } }
        .accessibilityLabel("Concepts of Impo gadgets: a desk robot, a wearable pendant, a tabletop speaker and a small camera")
    }

    private func concept(_ name: String, width: CGFloat, x: CGFloat, y: CGFloat, tilt: Double, delay: Double) -> some View {
        GeometryReader { geometry in
            // Each concept is its own ivory card, like a print on the desk: the renders carry their own studio background.
            Image(name).resizable().scaledToFit()
                .frame(width: geometry.size.width * width)
                .clipShape(RoundedRectangle(cornerRadius: geometry.size.width * width * 0.12))
                .shadow(color: .black.opacity(0.10), radius: 14, y: 8)
                .rotationEffect(.degrees(tilt))
                .offset(y: floating ? -6 : 6)
                .animation(.easeInOut(duration: 3.2).repeatForever(autoreverses: true).delay(delay), value: floating)
                .position(x: geometry.size.width * (0.5 + x), y: geometry.size.height * (0.5 + y))
        }.accessibilityHidden(true)
    }

    private var offer: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            HStack(spacing: AppSpace.s2) {
                ImpoIcon("waypoints", size: 15).foregroundStyle(InstantStyle.icon)
                Text("The launch offer").font(AppFont.eyebrow).foregroundStyle(InstantStyle.muted).textCase(.uppercase).accessibilityLabel("The launch offer")
            }
            Text("Keep Impo Pro for six months and one of the first gadgets is yours, free.").font(AppFont.h3)
            Text("Pro also brings the Power model and Rewinds up to 8 hours today. The offer counts your months of Pro from the day you subscribe; we will tell you how to claim your gadget when they launch.")
                .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
            if app.isPro {
                let months = app.plan?.since.map { Calendar.current.dateComponents([.month], from: $0, to: Date()).month ?? 0 } ?? 0
                Text("You're on Impo Pro · \(min(months, 6)) of 6 months").font(AppFont.ui.weight(.medium)).foregroundStyle(InstantStyle.forest)
                    .accessibilityIdentifier("gadgets.offer.progress")
            } else if signedIn {
                Button { app.paywall = .gadget } label: { Text("Get Impo Pro") }
                    .buttonStyle(PrimaryButtonStyle()).accessibilityIdentifier("gadgets.offer")
            } else {
                Text("Sign in to get Impo Pro.").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
            }
        }.padding(AppSpace.s5).frame(maxWidth: .infinity, alignment: .leading)
            .paperSurface()
    }
}

private struct GadgetConnectionStatus: View {
    let gadget: Gadget
    var stale = false
    var body: some View {
        HStack(spacing: 7) {
            Circle().frame(width: 6, height: 6).accessibilityHidden(true)
            Text(stale ? "Connection unknown" : gadget.connectionLabel)
        }.font(AppFont.meta.weight(.medium))
            .foregroundStyle(stale || !gadget.online ? InstantStyle.muted : InstantStyle.success)
            .accessibilityElement(children: .combine)
    }
}

private struct GadgetDetailView: View {
    @Environment(AppModel.self) private var app
    @Environment(GadgetsModel.self) private var store
    @Environment(ConversationsModel.self) private var conversations
    let gadget: Gadget
    let onBack: () -> Void
    @State private var deviceDetails = false
    @State private var removing = false
    @State private var renaming = false
    @State private var opening = false
    @State private var openError: String?
    @State private var thread: ConversationThreadModel?

    var body: some View {
        VStack(spacing: 0) {
            ZStack {
                Text(gadget.name).font(AppFont.navigationTitle).lineLimit(1).truncationMode(.tail)
                    .padding(.horizontal, 60).accessibilityAddTraits(.isHeader)
                HStack(spacing: AppSpace.s2) {
                CircleButton(symbol: "arrow-left", label: "Back to Gadgets", action: onBack)
                    .fixedSize().accessibilityIdentifier("gadget.back")
                Spacer(minLength: AppSpace.s2)
                Menu {
                    Button("Refresh gadget") { Task { await store.refresh(using: app) } }
                        .accessibilityIdentifier("gadget.refresh")
                    Button("Rename gadget", action: beginRename)
                    Button("Remove gadget", role: .destructive, action: beginRemove)
                } label: {
                    ImpoIcon("ellipsis", size: 19).frame(width: 44, height: 44)
                        .foregroundStyle(InstantStyle.iconStrong)
                        .instantGlass(cornerRadius: 22).clipShape(Circle())
                }.fixedSize().disabled(store.changingID != nil).accessibilityLabel("Gadget options").accessibilityIdentifier("gadget.options")
                }
            }.padding(.horizontal, AppSpace.s4 + 2).frame(minHeight: AppLayout.headerHeight)
            GadgetConnectionStatus(gadget: gadget, stale: store.error != nil)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, AppLayout.pageInset).padding(.bottom, AppSpace.s3)
            Picker("Gadget view", selection: $deviceDetails) {
                Text("Conversation").tag(false)
                Text("Device").tag(true)
            }.pickerStyle(.segmented).padding(.horizontal, AppLayout.pageInset).padding(.bottom, AppSpace.s3).accessibilityIdentifier("gadget.sections")
            if let error = store.mutationError, !renaming {
                Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                    .padding(.horizontal, AppLayout.pageInset).padding(.bottom, AppSpace.s3)
                    .accessibilityIdentifier("gadget.edit.error")
            }
            if deviceDetails { details }
            else {
                if !gadget.online || store.error != nil {
                    Text(store.error != nil ? "Connection status is unavailable. Device actions may fail." : "Offline · You can keep talking here. Device actions need this gadget online.")
                        .font(AppFont.meta).foregroundStyle(InstantStyle.muted).padding(.horizontal, AppLayout.pageInset).padding(.bottom, AppSpace.s2)
                        .accessibilityIdentifier("gadget.offline")
                }
                if let thread {
                    GeometryReader { viewport in
                        ConversationView(thread: thread, embedded: true).id(thread.taskId)
                            .frame(width: viewport.size.width, height: viewport.size.height)
                    }
                } else if gadget.conversation != nil {
                    ProgressView("Loading conversation…").frame(maxWidth: .infinity, maxHeight: .infinity)
                } else {
                    VStack(alignment: .leading, spacing: AppSpace.s3) {
                        Text("A conversation for this gadget").font(AppFont.h2)
                        Text(gadget.hasConnected ? "Start here or speak to your gadget. Its messages and events share this conversation." : "Finish connecting this gadget to start its conversation.")
                            .foregroundStyle(InstantStyle.muted)
                        if gadget.hasConnected {
                            Button(opening ? "Opening…" : "Open conversation", action: openConversation)
                                .buttonStyle(PrimaryButtonStyle()).disabled(opening).accessibilityIdentifier("gadget.conversation.open")
                        }
                        if let openError { Text(openError).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted) }
                    }.padding(AppLayout.pageInset).frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                        .accessibilityIdentifier("gadget.conversation.pending")
                }
            }
        }
        .task(id: gadget.conversation?.taskId) {
            guard let reference = gadget.conversation else { thread?.stop(); thread = nil; return }
            guard reference.taskId != thread?.taskId else { return }
            thread?.stop()
            thread = conversations.thread(for: reference.taskId, app: app, observesExternalMessages: true)
        }
        .onChange(of: deviceDetails) { _, showing in
            if showing { UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil) }
        }
        .swipeBack(enabled: !renaming && !removing) {
            UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
            onBack()
        }
        .alert("Remove \(gadget.name)?", isPresented: $removing) {
            Button("Remove gadget", role: .destructive) {
                Task { _ = await store.remove(gadget, using: app) }
            }
            Button("Cancel", role: .cancel) {}
        } message: { Text("This disconnects the gadget from your account. Its conversation is kept in Conversations. Set it up again to reconnect.") }
        .sheet(isPresented: $renaming) {
            GadgetRenameView(gadget: gadget)
                .presentationDetents([.medium]).presentationDragIndicator(.visible).presentationBackground(InstantStyle.paper)
        }
    }

    private func beginRename() { store.mutationError = nil; renaming = true }
    private func beginRemove() { store.mutationError = nil; removing = true }

    private func openConversation() {
        guard let client = app.listeningClient() else { return }
        let owner = app.listeningScope
        opening = true; openError = nil
        Task {
            defer { opening = false }
            do {
                _ = try await client.openGadgetConversation(pairingId: gadget.pairingId)
                guard owner == app.listeningScope else { return }
                await store.refresh(using: app)
            } catch {
                if owner == app.listeningScope { openError = "Couldn't open this conversation. Try again." }
            }
        }
    }

    private var details: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: AppSpace.s6) {
                VStack(alignment: .leading, spacing: AppSpace.s3) {
                    SectionEyebrow(text: "Connection")
                    VStack(spacing: AppSpace.s3) {
                        LabeledContent("Status") { GadgetConnectionStatus(gadget: gadget, stale: store.error != nil) }
                        LabeledContent("Type", value: gadget.originLabel).accessibilityIdentifier("gadget.origin")
                        if let platform = gadget.platform { LabeledContent("Platform", value: platform) }
                        if let version = gadget.version { LabeledContent("Version", value: version) }
                    }.font(AppFont.bodySmall)
                    Text("Device actions use this gadget's connection and capabilities.").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                    if !gadget.isSetUp {
                        Text("Describe this gadget on the [Impo developer platform](https://impo.ai/developers/) to give the agent its instructions.")
                            .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).accessibilityIdentifier("gadget.setup.hint")
                    }
                }
                if !capabilityNames.isEmpty {
                    VStack(alignment: .leading, spacing: 0) {
                        SectionEyebrow(text: "Capabilities")
                            .padding(.bottom, AppSpace.s1)
                        ForEach(capabilityNames, id: \.self) { name in
                            Text(name.replacingOccurrences(of: "_", with: " ").capitalized)
                                .font(AppFont.ui).frame(maxWidth: .infinity, alignment: .leading)
                                .padding(.vertical, AppSpace.s3)
                            Rectangle().fill(InstantStyle.border).frame(height: 1)
                        }
                    }
                }
                if let events = gadget.events, !events.isEmpty {
                    VStack(alignment: .leading, spacing: 0) {
                        SectionEyebrow(text: "Event triggers").padding(.bottom, AppSpace.s1)
                        ForEach(events, id: \.name) { event in
                            VStack(alignment: .leading, spacing: AppSpace.s1) {
                                Text(event.name.replacingOccurrences(of: "_", with: " ").capitalized).font(AppFont.rowTitle)
                                if !event.description.isEmpty { Text(event.description).font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
                            }.frame(maxWidth: .infinity, alignment: .leading).padding(.vertical, AppSpace.s3)
                            Rectangle().fill(InstantStyle.border).frame(height: 1)
                        }
                    }
                }
                if let instructions = gadget.instructions, !instructions.isEmpty {
                    VStack(alignment: .leading, spacing: AppSpace.s2) {
                        SectionEyebrow(text: "About this gadget")
                        Text(instructions).font(AppFont.body).foregroundStyle(InstantStyle.muted).textSelection(.enabled)
                    }
                }
                if let error = store.error { Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted) }
            }.frame(maxWidth: .infinity, alignment: .leading).padding(AppLayout.pageInset)
        }.scrollIndicators(.hidden).accessibilityIdentifier("gadget.device")
        .safeAreaInset(edge: .bottom, spacing: 0) {
            VStack(spacing: AppSpace.s1) {
                Button(action: beginRename) { Text("Rename gadget").frame(maxWidth: .infinity, minHeight: 44) }
                    .buttonStyle(SecondaryButtonStyle())
                    .accessibilityIdentifier("gadget.rename.\(gadget.id)")
                Button(role: .destructive, action: beginRemove) { Text("Remove gadget").frame(maxWidth: .infinity, minHeight: 44) }
                    .buttonStyle(TextButtonStyle())
                    .accessibilityIdentifier("gadget.remove.\(gadget.id)")
            }.disabled(store.changingID != nil)
                .padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s2)
                .background(InstantStyle.paper)
        }
    }

    private var capabilityNames: [String] {
        (gadget.capabilities ?? [:]).filter { $0.value != .bool(false) && $0.value != .null }.keys.sorted()
    }
}

private struct GadgetRenameView: View {
    @Environment(AppModel.self) private var app
    @Environment(GadgetsModel.self) private var store
    @Environment(\.dismiss) private var dismiss
    let gadget: Gadget
    @State private var name: String
    @FocusState private var focused: Bool

    init(gadget: Gadget) {
        self.gadget = gadget
        _name = State(initialValue: gadget.name)
    }

    private var validName: Bool {
        GadgetsModel.validName(name)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s4) {
            HStack {
                Button { dismiss() } label: { Text("Cancel").frame(minWidth: 44, minHeight: 44) }.disabled(store.changingID != nil)
                Spacer()
                Text("Rename gadget").font(AppFont.navigationTitle)
                Spacer()
                Button {
                    Task { if await store.rename(gadget, name: name, using: app) { dismiss() } }
                } label: { Text(store.changingID != nil ? "Saving…" : "Save").frame(minWidth: 44, minHeight: 44) }
                    .disabled(!validName || store.changingID != nil).accessibilityIdentifier("gadget.rename.save")
            }
            VStack(alignment: .leading, spacing: AppSpace.s2) {
                Text("Gadget name").font(AppFont.body).foregroundStyle(InstantStyle.muted)
                TextField("Gadget name", text: $name).font(AppFont.body).focused($focused)
                    .padding(.horizontal, AppSpace.s3).frame(minHeight: 44).fieldSurface(focused: focused)
                    .disabled(store.changingID != nil).accessibilityIdentifier("gadget.rename.name")
                Text("Use a name with 1–80 characters.").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
            }
            if let error = store.mutationError {
                Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).accessibilityIdentifier("gadget.rename.error")
            }
            Spacer(minLength: 0)
        }.padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s4).foregroundStyle(InstantStyle.ink).tint(InstantStyle.forest)
            .interactiveDismissDisabled(store.changingID != nil).onAppear { focused = true }
    }
}

private struct GadgetSetupView: View {
    let setup: GadgetSetupModel
    let onDone: () -> Void
    @State private var ssid = ""
    @State private var password = ""

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s4) {
            switch setup.step {
            case .unavailable(let message):
                heading("Bluetooth is needed", message)
            case .searching:
                heading("Looking for your gadget", "Turn it on and keep it nearby. A gadget that has been used before must be reset first: hold its button for 5 seconds.")
                if setup.nearby.isEmpty {
                    progress("Searching…")
                } else {
                    VStack(spacing: 0) {
                        ForEach(Array(setup.nearby.enumerated()), id: \.element.id) { index, gadget in
                            Button { setup.connect(gadget) } label: {
                                ListRowLabel(icon: "bluetooth", title: gadget.name, detail: gadget.isSetUp ? "Already set up · reset it to pair" : nil)
                            }.buttonStyle(RowPressStyle()).disabled(gadget.isSetUp).accessibilityIdentifier("gadget.nearby.\(gadget.name)")
                        }
                    }
                }
            case .connecting:
                heading("Connecting to \(setup.gadgetName)", "Keep your iPhone close to the gadget.")
                progress("Opening a secure setup session…")
            case .confirm:
                heading("Press the button on your gadget", "A short press on \(setup.gadgetName) confirms that this is the gadget you're holding.")
                progress("Waiting for the press…")
            case .wifi:
                heading("Choose Wi-Fi for \(setup.gadgetName)", "The gadget uses this network on its own. The password goes straight to the gadget over the encrypted session.")
                if let error = setup.wifiError {
                    StatusLine(text: error, tone: .attention).accessibilityIdentifier("gadget.wifi.error")
                }
                wifiForm
            case .joining(let status):
                heading("Setting up \(setup.gadgetName)", "This takes up to a minute.")
                progress(status)
            case .done:
                heading("\(setup.gadgetName) is ready", "It's connected to your account. Try saying something to it.")
                GadgetActionButton(title: "Done", symbol: "checkmark", action: onDone).accessibilityIdentifier("gadget.setup.done")
            case .failed(let message):
                heading("Setup didn't finish", message)
                GadgetActionButton(title: "Try again", symbol: "arrow.clockwise") { setup.start() }.accessibilityIdentifier("gadget.setup.retry")
            }
        }
    }

    @ViewBuilder private var wifiForm: some View {
        VStack(spacing: AppSpace.s3) {
            TextField("Network name", text: $ssid)
                .textInputAutocapitalization(.never).autocorrectionDisabled()
                .padding(.horizontal, AppSpace.s3).frame(minHeight: 44).fieldSurface().accessibilityIdentifier("gadget.wifi.ssid")
            SecureField("Password", text: $password)
                .padding(.horizontal, AppSpace.s3).frame(minHeight: 44).fieldSurface().accessibilityIdentifier("gadget.wifi.password")
        }
        GadgetActionButton(title: "Connect", symbol: "wifi") { setup.join(ssid: ssid, password: password) }
            .disabled(ssid.trimmingCharacters(in: .whitespaces).isEmpty || password.isEmpty)
            .accessibilityIdentifier("gadget.wifi.connect")
        HStack {
            SectionEyebrow(text: "Networks the gadget can see")
            Spacer()
            if setup.isScanningWiFi { ProgressView().controlSize(.small).tint(InstantStyle.forest) }
            else { Button("Scan again") { setup.scanWiFi() }.font(AppFont.bodySmall).frame(minHeight: 44) }
        }.padding(.top, AppSpace.s1)
        if !setup.networks.isEmpty {
            VStack(spacing: 0) {
                ForEach(Array(setup.networks.enumerated()), id: \.element.id) { index, network in
                    if index > 0 { Rectangle().fill(InstantStyle.border).frame(height: 1).padding(.leading, AppSpace.s3) }
                    Button { ssid = network.ssid } label: {
                        HStack {
                            Text(network.ssid).font(AppFont.body)
                            Spacer()
                            if ssid == network.ssid { ImpoIcon("checkmark").foregroundStyle(InstantStyle.forest) }
                            if network.secure { ImpoIcon("lock.fill", size: 12).foregroundStyle(InstantStyle.muted) }
                        }.padding(.horizontal, AppSpace.s3).frame(minHeight: 48).contentShape(Rectangle())
                    }.buttonStyle(RowPressStyle())
                }
            }.paperSurface(cornerRadius: AppRadii.lg)
        }
    }

    private func heading(_ title: String, _ detail: String) -> some View {
        PageHeading(title: title, subtitle: detail)
    }

    private func progress(_ text: String) -> some View {
        HStack(spacing: AppSpace.s2) {
            ProgressView().controlSize(.small).tint(InstantStyle.forest)
            Text(text).font(AppFont.meta.weight(.medium)).foregroundStyle(InstantStyle.forest)
        }.accessibilityIdentifier("gadget.setup.progress")
    }
}

private struct GadgetActionButton: View {
    let title: String
    let symbol: String
    let action: () -> Void
    var body: some View {
        Button(action: action) { ImpoLabel(title, icon: symbol) }
            .buttonStyle(PrimaryButtonStyle())
    }
}
