import Foundation

// Local integration harness. Only synthetic profiles, no browser or Keychain.
@main
struct Integration {
    static func main() throws {
        var collector = Collector()
        var panels = [Panel]()
        while let line = readLine(), !line.isEmpty {
            if let result = try collector.scan(line) { panels = result }
        }
        guard panels.count == 6, panels.first?.password == "test&+" else { exit(2) }
        print("frames-ok")
        fflush(stdout)
        guard let ip = localAddresses().first else { print("no-private-address"); exit(3) }
        let receiver = Receiver()
        receiver.start(ip:ip) { event in
            switch event {
            case .ready(let invite):
                print(invite.qr)
                fflush(stdout)
            case .review(let incoming):
                guard incoming.map(\.id) == panels.map(\.id) else { exit(4) }
                receiver.stop(saved:true)
                DispatchQueue.main.asyncAfter(deadline:.now()+1) { exit(0) }
            case .failed: exit(5)
            }
        }
        DispatchQueue.main.asyncAfter(deadline:.now()+25) { exit(6) }
        dispatchMain()
    }
}
