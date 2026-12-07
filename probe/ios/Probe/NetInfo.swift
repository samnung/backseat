import Foundation
import Darwin

enum Role {
    case hotspotPhone, joinedPhone, none

    var text: String {
        switch self {
        case .hotspotPhone: return "This phone is the hotspot"
        case .joinedPhone: return "Joined to a hotspot"
        case .none: return "Not on an iPhone hotspot"
        }
    }
}

enum NetInfo {
    /// IPv4 addresses per interface name, via getifaddrs.
    static func ipv4Addresses() -> [(name: String, addr: String)] {
        var result: [(String, String)] = []
        var head: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&head) == 0, let first = head else { return result }
        defer { freeifaddrs(head) }
        var p: UnsafeMutablePointer<ifaddrs>? = first
        while let cur = p {
            if let sa = cur.pointee.ifa_addr, sa.pointee.sa_family == UInt8(AF_INET) {
                var buf = [CChar](repeating: 0, count: Int(INET_ADDRSTRLEN))
                var sin = UnsafeRawPointer(sa).load(as: sockaddr_in.self)
                if inet_ntop(AF_INET, &sin.sin_addr, &buf, socklen_t(INET_ADDRSTRLEN)) != nil {
                    result.append((String(cString: cur.pointee.ifa_name), String(cString: buf)))
                }
            }
            p = cur.pointee.ifa_next
        }
        return result
    }

    static func role() -> Role {
        let addrs = ipv4Addresses()
        if addrs.contains(where: { $0.name == "bridge100" && $0.addr == "172.20.10.1" }) { return .hotspotPhone }
        if addrs.contains(where: { $0.name == "en0" && $0.addr.hasPrefix("172.20.10.") }) { return .joinedPhone }
        return .none
    }
}
