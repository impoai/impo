import SwiftUI
import InstantClient

struct GoalSection: View {
    @Environment(AppModel.self) private var app
    @Environment(ConversationsModel.self) private var tasks
    @State private var removal: UserModel.Thread?

    var body: some View {
        let goals = tasks.goals
        VStack(alignment: .leading, spacing: 0) {
            HStack(alignment: .center, spacing: AppSpace.s2) {
                Text("Goals").textCase(.uppercase)
                Text(goals.count, format: .number).monospacedDigit()
            }.font(AppFont.eyebrow).foregroundStyle(InstantStyle.muted)
                .accessibilityElement(children: .combine).accessibilityAddTraits(.isHeader)
                .frame(minHeight: 44).padding(.horizontal, AppSpace.s3)
            if let error = tasks.goalError {
                status(error).accessibilityIdentifier("goal.error")
            }
            if goals.isEmpty, tasks.goalsLoaded {
                status(String(localized: "No goals yet. What you want to do or follow appears here as it comes up in chat."))
                    .accessibilityIdentifier("goal.empty")
            } else if !tasks.goalsLoaded, tasks.goalError == nil {
                ProgressView().padding(AppSpace.s3).accessibilityIdentifier("goal.loading")
            }
            ForEach(goals) { goal in row(goal) }
        }
        .confirmationDialog(String(localized: "Remove this goal?"), isPresented: Binding(get: { removal != nil }, set: { if !$0 { removal = nil } }),
                            titleVisibility: .visible, presenting: removal) { goal in
            Button("Remove goal", role: .destructive) { Task { await tasks.removeGoal(goal.id, using: app) } }
        } message: { goal in
            Text("\(app.agentReference) stops following “\(goal.title)” and posts no more updates about it.")
        }
    }

    private func status(_ text: String) -> some View {
        Text(text).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading).padding(.horizontal, AppSpace.s3)
    }

    private func row(_ goal: UserModel.Thread) -> some View {
        HStack(alignment: .top, spacing: 0) {
            Button { Task { await tasks.finishGoal(goal.id, using: app) } } label: {
                ImpoIcon("circle", size: 20).foregroundStyle(InstantStyle.icon).frame(width: 44, height: 44).contentShape(Rectangle())
            }.buttonStyle(.plain).accessibilityLabel(String(localized: "Mark “\(goal.title)” as done"))
                .accessibilityIdentifier("goal.done")
            VStack(alignment: .leading, spacing: AppSpace.s1) {
                Text(goal.title).font(AppFont.body).foregroundStyle(InstantStyle.ink)
                if let summary = goal.summary, !summary.isEmpty {
                    Text(summary).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                }
                if let end = goal.endsAt.flatMap(AboutYouText.date) {
                    Text("Due \(String(describing: AboutYouText.day(end)))").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                }
            }.fixedSize(horizontal: false, vertical: true).frame(maxWidth: .infinity, alignment: .leading)
                .padding(.vertical, AppSpace.s3).accessibilityElement(children: .combine)
            Button { removal = goal } label: {
                ImpoIcon("trash-2", size: 17).foregroundStyle(InstantStyle.icon).frame(width: 44, height: 44).contentShape(Rectangle())
            }.buttonStyle(.plain).accessibilityLabel(String(localized: "Remove goal")).accessibilityIdentifier("goal.remove")
        }.accessibilityElement(children: .contain).accessibilityIdentifier("goal.row")
    }
}
