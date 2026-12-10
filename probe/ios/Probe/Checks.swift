import Foundation
import Network

struct CheckResult: Identifiable {
    let id: String      // "C1" ... "C6"
    let title: String
    let passed: Bool
    let detail: String
}

enum Checks {
    static let port = 8765
    static let serviceType = "_backseat._tcp"
    static let okPrefix = "backseat-probe ok"
    static let permissionOff = "Local Network permission is off — turn it on in Settings > Privacy & Security > Local Network"

    // MARK: - Run everything

    /// Runs all six checks; `report` is called once per check as soon as it finishes.
    static func runAll(typed: String, report: @escaping @MainActor (CheckResult) -> Void) async {
        await withTaskGroup(of: Void.self) { group in
            group.addTask { await report(await c1()) }
            group.addTask { await report(await c6(typed: typed)) }
            group.addTask {
                let outcome = await browse()
                await report(c2(outcome))
                async let r3 = c3(outcome)
                async let r4 = c4(outcome)
                async let r5 = c5(outcome)
                await report(await r3)
                await report(await r4)
                await report(await r5)
            }
        }
    }

    // MARK: - C1 IPv4 direct (URLSession)

    static func c1() async -> CheckResult {
        let title = "IPv4 direct"
        let start = Date()
        var lastError = "no reply"
        let found: (String, String)? = await withTaskGroup(of: (String, HTTPOutcome).self) { group in
            for n in 2...14 {
                let host = "172.20.10.\(n)"
                group.addTask { (host, await httpPing(urlString: "http://\(host):\(port)/ping", timeout: 2)) }
            }
            for await (host, outcome) in group {
                switch outcome {
                case .ok(let seen):
                    group.cancelAll()
                    return (host, seen)
                case .failed(let why):
                    lastError = why
                }
            }
            return nil
        }
        let secs = String(format: "%.2f", Date().timeIntervalSince(start))
        if let (host, seen) = found {
            return CheckResult(id: "C1", title: title, passed: true,
                               detail: "\(host) answered in \(secs) s (it saw us as \(seen))")
        }
        return CheckResult(id: "C1", title: title, passed: false,
                           detail: "nothing answered on 172.20.10.2-14 within 2 s (last error: \(lastError))")
    }

    // MARK: - C2 Bonjour (NWBrowser)

    struct Found {
        let endpoint: NWEndpoint
        let name: String
        let txt: [String: String]
    }

    enum BrowseOutcome {
        case found(Found)
        case notFound
        case denied
        case failed(String)
    }

    // kDNSServiceErr_PolicyDenied: what NWBrowser reports when Local Network access is off.
    private static func isPolicyDenied(_ error: NWError) -> Bool {
        if case .dns(let code) = error, code == -65570 { return true }
        return "\(error)".contains("PolicyDenied")
    }

    static func browse() async -> BrowseOutcome {
        await oneShot { finish in
            let q = DispatchQueue(label: "probe.browse")
            let browser = NWBrowser(for: .bonjourWithTXTRecord(type: serviceType, domain: nil), using: .tcp)
            let box = Box()             // only touched on queue q
            let done: (BrowseOutcome) -> Void = { outcome in
                browser.cancel()
                finish(outcome)
            }
            browser.stateUpdateHandler = { state in
                switch state {
                case .waiting(let err):
                    if isPolicyDenied(err) { done(.denied) } else { box.lastWaiting = "\(err)" }
                case .failed(let err):
                    done(isPolicyDenied(err) ? .denied : .failed("\(err)"))
                default: break
                }
            }
            browser.browseResultsChangedHandler = { results, _ in
                for r in results {
                    var name = "?"
                    if case .service(let n, _, _, _) = r.endpoint { name = n }
                    var txt: [String: String] = [:]
                    if case .bonjour(let rec) = r.metadata { txt = rec.dictionary }
                    let f = Found(endpoint: r.endpoint, name: name, txt: txt)
                    if !txt.isEmpty { done(.found(f)); return }
                    box.fallback = f
                }
            }
            browser.start(queue: q)
            q.asyncAfter(deadline: .now() + 5) {
                if let f = box.fallback { done(.found(f)) }
                else if let w = box.lastWaiting { done(.failed("browser stuck waiting: \(w)")) }
                else { done(.notFound) }
            }
        }
    }

    static func c2(_ outcome: BrowseOutcome) -> CheckResult {
        let title = "Found by Bonjour"
        switch outcome {
        case .found(let f):
            let txt = f.txt.isEmpty ? "(no TXT record)" : f.txt.sorted { $0.key < $1.key }.map { "\($0.key)=\($0.value)" }.joined(separator: " ")
            return CheckResult(id: "C2", title: title, passed: true, detail: "\"\(f.name)\" TXT: \(txt)")
        case .notFound:
            return CheckResult(id: "C2", title: title, passed: false, detail: "no \(serviceType) service found in 5 s")
        case .denied:
            return CheckResult(id: "C2", title: title, passed: false, detail: permissionOff)
        case .failed(let why):
            return CheckResult(id: "C2", title: title, passed: false, detail: "browser failed: \(why)")
        }
    }

    // MARK: - C3 / C4 NWConnection to the Bonjour result

    static func c3(_ outcome: BrowseOutcome) async -> CheckResult {
        let title = "Connect to Bonjour result"
        guard case .found(let f) = outcome else {
            return CheckResult(id: "C3", title: title, passed: false, detail: "needs C2 (no Bonjour result)")
        }
        let r = await connectPing(f.endpoint, ipv6Only: false)
        return CheckResult(id: "C3", title: title, passed: r.ok, detail: r.detail)
    }

    static func c4(_ outcome: BrowseOutcome) async -> CheckResult {
        let title = "Same, IPv6 only"
        guard case .found(let f) = outcome else {
            return CheckResult(id: "C4", title: title, passed: false, detail: "needs C2 (no Bonjour result)")
        }
        let r = await connectPing(f.endpoint, ipv6Only: true)
        // A "pass" over IPv4 would not answer the question this check asks.
        if r.ok && r.family != "IPv6" {
            return CheckResult(id: "C4", title: title, passed: false, detail: "connected over \(r.family) although IPv6 was forced: \(r.detail)")
        }
        return CheckResult(id: "C4", title: title, passed: r.ok, detail: r.detail)
    }

    private struct ConnOutcome {
        let ok: Bool
        let family: String   // "IPv4", "IPv6", "other" or "unknown"
        let detail: String
    }

    private static func connectPing(_ endpoint: NWEndpoint, ipv6Only: Bool) async -> ConnOutcome {
        await oneShot { finish in
            let q = DispatchQueue(label: "probe.conn")
            let params = NWParameters.tcp
            if ipv6Only, let ip = params.defaultProtocolStack.internetProtocol as? NWProtocolIP.Options {
                ip.version = .v6
            }
            let conn = NWConnection(to: endpoint, using: params)
            let box = Box()             // only touched on queue q
            let done: (Bool, String) -> Void = { ok, text in
                conn.cancel()
                finish(ConnOutcome(ok: ok, family: box.family, detail: text))
            }
            func receiveMore() {
                conn.receive(minimumIncompleteLength: 1, maximumLength: 4096) { data, _, isComplete, error in
                    if let data { box.received.append(data) }
                    if let error { done(false, "\(box.remote): read error \(error)"); return }
                    if isComplete {
                        switch parseHTTP(box.received) {
                        case .ok(let seen): done(true, "\(box.family) \(box.remote) (it saw us as \(seen))")
                        case .failed(let why): done(false, "\(box.family) \(box.remote): \(why)")
                        }
                    } else {
                        receiveMore()
                    }
                }
            }
            conn.stateUpdateHandler = { state in
                switch state {
                case .ready:
                    box.lastState = "ready"
                    if case .hostPort(let host, let port)? = conn.currentPath?.remoteEndpoint {
                        switch host {
                        case .ipv4(let a): box.family = "IPv4"; box.remote = "\(a):\(port)"
                        case .ipv6(let a): box.family = "IPv6"; box.remote = "[\(a)]:\(port)"
                        case .name(let n, _): box.family = "other"; box.remote = "\(n):\(port)"
                        @unknown default: break
                        }
                    }
                    let req = "GET /ping HTTP/1.0\r\nHost: backseat\r\nConnection: close\r\n\r\n"
                    conn.send(content: Data(req.utf8), completion: .contentProcessed { err in
                        if let err { done(false, "\(box.remote): send error \(err)") } else { receiveMore() }
                    })
                case .waiting(let err):
                    box.lastState = isPolicyDenied(err) ? permissionOff : "waiting: \(err)"
                    if isPolicyDenied(err) { done(false, permissionOff) }
                case .failed(let err):
                    done(false, isPolicyDenied(err) ? permissionOff : "connection failed: \(err)")
                case .setup: box.lastState = "setup"
                case .preparing: box.lastState = "preparing (resolving or connecting)"
                case .cancelled: break
                @unknown default: break
                }
            }
            conn.start(queue: q)
            q.asyncAfter(deadline: .now() + 5) { done(false, "timed out after 5 s (state: \(box.lastState))") }
        }
    }

    // MARK: - C5 IPv6 literal (URLSession)

    static func c5(_ outcome: BrowseOutcome) async -> CheckResult {
        let title = "IPv6 literal"
        guard case .found(let f) = outcome else {
            return CheckResult(id: "C5", title: title, passed: false, detail: "needs C2 (no TXT record, so no v6 addresses)")
        }
        let addrs = (f.txt["v6"] ?? "").split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
        if addrs.isEmpty {
            return CheckResult(id: "C5", title: title, passed: false, detail: "TXT v6 is empty: the Android advertised no global or unique-local IPv6 address")
        }
        var lastError = "no reply"
        let found: (String, String)? = await withTaskGroup(of: (String, HTTPOutcome).self) { group in
            for a in addrs {
                group.addTask { (a, await httpPing(urlString: "http://[\(a)]:\(port)/ping", timeout: 3)) }
            }
            for await (a, outcome) in group {
                switch outcome {
                case .ok(let seen):
                    group.cancelAll()
                    return (a, seen)
                case .failed(let why):
                    lastError = "\(a): \(why)"
                }
            }
            return nil
        }
        if let (a, seen) = found {
            return CheckResult(id: "C5", title: title, passed: true, detail: "[\(a)] answered (it saw us as \(seen))")
        }
        return CheckResult(id: "C5", title: title, passed: false,
                           detail: "none of \(addrs.count) address(es) answered within 3 s (last error: \(lastError))")
    }

    // MARK: - C6 typed address (URLSession)

    static func c6(typed: String) async -> CheckResult {
        let title = "Typed address"
        var host = typed.trimmingCharacters(in: .whitespacesAndNewlines)
        if host.isEmpty {
            return CheckResult(id: "C6", title: title, passed: false, detail: "no address typed")
        }
        if host.contains(":") && !host.hasPrefix("[") { host = "[\(host)]" }
        switch await httpPing(urlString: "http://\(host):\(port)/ping", timeout: 3) {
        case .ok(let seen): return CheckResult(id: "C6", title: title, passed: true, detail: "\(host) answered (it saw us as \(seen))")
        case .failed(let why): return CheckResult(id: "C6", title: title, passed: false, detail: "\(host): \(why)")
        }
    }

    // MARK: - HTTP helpers

    enum HTTPOutcome {
        case ok(seenAs: String)     // second line of the body: the address the Android saw
        case failed(String)
    }

    /// PASS only for HTTP 200 with a body that starts with "backseat-probe ok".
    static func httpPing(urlString: String, timeout: TimeInterval) async -> HTTPOutcome {
        guard let url = URL(string: urlString) else { return .failed("bad URL \(urlString)") }
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = timeout
        config.timeoutIntervalForResource = timeout
        config.waitsForConnectivity = false
        let session = URLSession(configuration: config)
        defer { session.finishTasksAndInvalidate() }
        do {
            let (data, response) = try await session.data(from: url)
            guard let http = response as? HTTPURLResponse else { return .failed("not an HTTP response") }
            guard http.statusCode == 200 else { return .failed("HTTP \(http.statusCode)") }
            return checkBody(String(decoding: data, as: UTF8.self))
        } catch {
            return .failed((error as NSError).localizedDescription)
        }
    }

    private static func checkBody(_ body: String) -> HTTPOutcome {
        guard body.hasPrefix(okPrefix) else {
            return .failed("unexpected body: \(body.prefix(40))")
        }
        let lines = body.split(separator: "\n", omittingEmptySubsequences: true)
        return .ok(seenAs: lines.count > 1 ? String(lines[1]).trimmingCharacters(in: .whitespacesAndNewlines) : "?")
    }

    /// Parses a raw HTTP/1.0 response read from a socket.
    private static func parseHTTP(_ data: Data) -> HTTPOutcome {
        let text = String(decoding: data, as: UTF8.self)
        guard let split = text.range(of: "\r\n\r\n") else { return .failed("no HTTP headers in reply") }
        let head = String(text[..<split.lowerBound])
        var body = String(text[split.upperBound...])
        guard head.hasPrefix("HTTP/"), head.split(separator: "\r\n").first?.contains(" 200") == true else {
            return .failed("not HTTP 200: \(head.split(separator: "\r\n").first ?? "")")
        }
        if head.lowercased().contains("transfer-encoding: chunked"), let nl = body.range(of: "\r\n") {
            body = String(body[nl.upperBound...])   // drop the first chunk-size line
        }
        return checkBody(body)
    }

    // MARK: - One-shot continuation

    /// Mutable state shared by the callbacks of one browse or connection; all of it is touched on one serial queue.
    private final class Box: @unchecked Sendable {
        var fallback: Found?        // a browse result seen without TXT yet
        var lastWaiting: String?
        var remote = "unknown"
        var family = "unknown"
        var lastState = "not started"
        var received = Data()
    }

    private final class Once {
        private let lock = NSLock()
        private var fired = false
        func first() -> Bool {
            lock.lock(); defer { lock.unlock() }
            if fired { return false }
            fired = true
            return true
        }
    }

    /// Bridges a callback API: `finish` may be called many times, only the first call counts.
    private static func oneShot<T>(_ start: (@escaping (T) -> Void) -> Void) async -> T {
        await withCheckedContinuation { cont in
            let once = Once()
            start { value in
                if once.first() { cont.resume(returning: value) }
            }
        }
    }
}
