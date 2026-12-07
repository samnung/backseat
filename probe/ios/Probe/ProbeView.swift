import SwiftUI
import UIKit

@MainActor
final class ProbeModel: ObservableObject {
    @Published var role: Role = NetInfo.role()
    @Published var typed = ""
    @Published var results: [String: CheckResult] = [:]
    @Published var running = false

    static let checkIds = ["C1", "C2", "C3", "C4", "C5", "C6"]
    static let titles = ["C1": "IPv4 direct", "C2": "Found by Bonjour", "C3": "Connect to Bonjour result",
                         "C4": "Same, IPv6 only", "C5": "IPv6 literal", "C6": "Typed address"]

    func runAll() async {
        guard !running else { return }
        running = true
        role = NetInfo.role()
        results = [:]
        await Checks.runAll(typed: typed) { [weak self] r in self?.results[r.id] = r }
        running = false
    }

    private func passed(_ id: String) -> Bool? { results[id]?.passed }

    /// Q1-Q5 answered from the six results and the role.
    var questions: [(label: String, answer: String)] {
        func verdict(_ p: Bool?) -> String { p == nil ? "not run yet" : (p! ? "PASS" : "FAIL") }
        func hotspotOnly(_ f: () -> String) -> String {
            switch role {
            case .hotspotPhone: return f()
            case .joinedPhone: return "run this on the other iPhone"
            case .none: return "not on an iPhone hotspot: cannot answer"
            }
        }
        func joinedOnly(_ f: () -> String) -> String {
            switch role {
            case .joinedPhone: return f()
            case .hotspotPhone: return "run this on the other iPhone"
            case .none: return "not on an iPhone hotspot: cannot answer"
            }
        }
        let c1 = passed("C1"), c2 = passed("C2"), c4 = passed("C4"), c5 = passed("C5")
        return [
            ("Q1 hotspot phone reaches the Android by IPv4 (C1)", hotspotOnly { verdict(c1) }),
            ("Q2 hotspot phone reaches the Android by IPv4 or Bonjour (C1 or C2)", hotspotOnly {
                guard c1 != nil, c2 != nil else { return "not run yet" }
                return verdict(c1! || c2!) }),
            ("Q3 joined phone reaches the Android by IPv4 (C1)", joinedOnly { verdict(c1) }),
            ("Q4 joined phone reaches the Android by IPv6 (C4 or C5)", joinedOnly {
                guard c4 != nil, c5 != nil else { return "not run yet" }
                let find = c2 == nil ? "?" : (c2! ? "yes" : "no")
                return "\(verdict(c4! || c5!)) (can find it, C2: \(find))" }),
            ("Q5 Android keeps serving while the screen is off", "read the log on the Android"),
        ]
    }

    var reportText: String {
        var s = "Role: \(role.text)\niOS: \(UIDevice.current.systemVersion)\n"
        s += "Typed address: \(typed.isEmpty ? "(none)" : typed)\n\n"
        for id in Self.checkIds {
            if let r = results[id] {
                s += "\(id) \(r.title): \(r.passed ? "PASS" : "FAIL") - \(r.detail)\n"
            } else {
                s += "\(id) \(Self.titles[id] ?? ""): not run\n"
            }
        }
        s += "\n"
        for q in questions { s += "\(q.label): \(q.answer)\n" }
        return s
    }
}

struct ProbeView: View {
    @StateObject private var model = ProbeModel()

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                Text(model.role.text)
                    .font(model.role == .none ? .title2.bold() : .headline)
                    .foregroundStyle(model.role == .none ? Color.red : Color.primary)
                Text("First run: allow Local Network when asked, then tap Run all again.")
                    .font(.footnote).foregroundStyle(.secondary)

                TextField("Android address (C6), e.g. 172.20.10.5", text: $model.typed)
                    .textFieldStyle(.roundedBorder)
                    .keyboardType(.numbersAndPunctuation)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()

                HStack {
                    Button(model.running ? "Running..." : "Run all") { Task { await model.runAll() } }
                        .buttonStyle(.borderedProminent).disabled(model.running)
                    Button("Copy report") { UIPasteboard.general.string = model.reportText }
                        .buttonStyle(.bordered)
                }

                ForEach(ProbeModel.checkIds, id: \.self) { id in
                    VStack(alignment: .leading, spacing: 2) {
                        if let r = model.results[id] {
                            Text("\(id) \(r.title): \(r.passed ? "PASS" : "FAIL")")
                                .font(.title3.bold())
                                .foregroundStyle(r.passed ? Color.green : Color.red)
                            Text(r.detail).font(.footnote)
                        } else {
                            Text("\(id) \(ProbeModel.titles[id] ?? ""): \(model.running ? "running..." : "not run")")
                                .font(.title3.bold()).foregroundStyle(.secondary)
                        }
                    }
                }

                Divider()
                ForEach(model.questions, id: \.label) { q in
                    VStack(alignment: .leading, spacing: 2) {
                        Text(q.label).font(.footnote.bold())
                        Text(q.answer).font(.footnote)
                    }
                }
            }
            .padding()
        }
        .task {
            // Simulator self-check: run once and print the report to stdout.
            if let host = ProcessInfo.processInfo.environment["PROBE_AUTORUN_HOST"] {
                model.typed = host
                await model.runAll()
                print("---PROBE REPORT BEGIN---")
                print(model.reportText)
                print("---PROBE REPORT END---")
            }
        }
    }
}
