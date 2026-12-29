import SwiftUI

/// One phone row shared by sign-in and Add phone: country button (flag, dial code), divider, formatted national number.
struct PhoneNumberField: View {
    @Binding var region: String
    @Binding var national: String
    var identifier: String
    var onSubmit: () -> Void = {}
    @State private var choosingCountry = false
    @FocusState private var focused: Bool

    /// E.164 when the typed number is valid for the chosen country.
    static func e164(region: String, national: String) -> String? { PhoneNumbers.e164(national, region: region) }

    var body: some View {
        HStack(spacing: 0) {
            Button { choosingCountry = true } label: {
                HStack(spacing: AppSpace.s1) {
                    Text(PhoneNumbers.flag(region)).font(.system(size: 20))
                    Text("+\(PhoneNumbers.country(region)?.dialCode ?? 1)").font(AppFont.body).foregroundStyle(InstantStyle.ink).monospacedDigit()
                    ImpoIcon("chevron-down", size: 14).foregroundStyle(InstantStyle.icon)
                }
                .padding(.leading, AppSpace.s4).padding(.trailing, AppSpace.s3)
                .frame(minHeight: 48).contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Country: \(String(describing: PhoneNumbers.country(region)?.name ?? region)), +\(String(describing: PhoneNumbers.country(region)?.dialCode ?? 1))")
            .accessibilityIdentifier("\(identifier).country")
            Rectangle().fill(InstantStyle.borderStrong).frame(width: 1, height: 24)
            TextField(PhoneNumbers.example(region), text: Binding(get: { national }, set: { typed in
                let entry = PhoneNumbers.entry(typed, region: region)
                region = entry.region
                national = entry.national
            }))
            .font(AppFont.body).monospacedDigit()
            .textContentType(.telephoneNumber).keyboardType(.phonePad)
            .focused($focused)
            .padding(.horizontal, AppSpace.s3).frame(minHeight: 48)
            .onSubmit(onSubmit)
            .accessibilityLabel("Phone number")
            .accessibilityIdentifier(identifier)
        }
        .fieldSurface(focused: focused)
        .sheet(isPresented: $choosingCountry) {
            CountryPicker(selected: region) { chosen in
                region = chosen
                national = PhoneNumbers.entry(national, region: chosen).national
                focused = true
            }
        }
    }
}

/// Searchable country list: United States and Canada first, then A–Z.
struct CountryPicker: View {
    let selected: String
    let choose: (String) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var search = ""

    var body: some View {
        NavigationStack {
            List {
                let matches = PhoneNumbers.search(search)
                if search.isEmpty {
                    Section {
                        ForEach(PhoneNumbers.pinned.compactMap(PhoneNumbers.country)) { row($0) }
                    }
                }
                Section {
                    ForEach(matches) { row($0) }
                }
                if matches.isEmpty {
                    Text("No matches").foregroundStyle(InstantStyle.muted).listRowBackground(Color.clear)
                }
            }
            .listStyle(.insetGrouped)
            .searchable(text: $search, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search countries")
            .navigationTitle("Country")
            .navigationBarTitleDisplayMode(.inline)
            .scrollContentBackground(.hidden).background(InstantStyle.paper)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
            }
            .tint(InstantStyle.forest)
        }
    }

    private func row(_ country: PhoneNumbers.Country) -> some View {
        Button { choose(country.id); dismiss() } label: {
            HStack(spacing: AppSpace.s3) {
                Text(country.flag).font(.system(size: 22))
                Text(country.name).foregroundStyle(InstantStyle.ink)
                Spacer()
                Text("+\(country.dialCode)").foregroundStyle(InstantStyle.muted).monospacedDigit()
                if country.id == selected { ImpoIcon("checkmark").foregroundStyle(InstantStyle.forest) }
            }
            .font(AppFont.body).contentShape(Rectangle())
        }
        .listRowBackground(InstantStyle.paperElevated)
        .accessibilityAddTraits(country.id == selected ? .isSelected : [])
        .accessibilityIdentifier("country.\(country.id)")
    }
}

/// The SMS code: one six-digit field that fills from Messages and submits itself when complete.
struct PhoneCodeField: View {
    @Binding var code: String
    var identifier: String
    var onComplete: (String) -> Void
    @FocusState private var focused: Bool

    var body: some View {
        TextField("6-digit code", text: Binding(get: { code }, set: { typed in
            let digits = String(typed.filter { $0.isASCII && $0.isNumber }.prefix(6))
            code = digits
            if digits.count == 6 { onComplete(digits) }
        }))
        .font(AppFont.h2).monospacedDigit().tracking(6)
        .textContentType(.oneTimeCode).keyboardType(.numberPad)
        .focused($focused)
        .padding(.horizontal, AppSpace.s4).frame(minHeight: 52)
        .fieldSurface(focused: focused)
        .onAppear { focused = true }
        .accessibilityLabel("Verification code")
        .accessibilityIdentifier(identifier)
    }
}
