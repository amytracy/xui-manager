import Foundation
import Vision

let data = Data(#"{"format":"xuimac1","profiles":[{"name":"Москва","host":"example.org","port":9443,"path":"/abc/","version":"v3.0","username":"user","node":false},{"name":"Node","host":"::1","port":443,"path":"/","version":"2.9","username":"test","node":true}]}"#.utf8)
let panels = try Panel.parse(data)
precondition(panels.count == 2 && panels[1].node)
precondition(panels[0].id == "https://example.org:9443/abc/")
precondition(panels[1].id == "https://[::1]:443/")
let v2 = try panels[1].loginRequest(password:"p+&",csrf:nil)
precondition(String(decoding:v2.httpBody!,as:UTF8.self) == "username=test&password=p%2B%26")
let v3 = try panels[0].loginRequest(password:"p+&",csrf:"token")
precondition(v3.url?.absoluteString == "https://example.org:9443/abc/login")
precondition(v3.value(forHTTPHeaderField:"X-CSRF-Token") == "token")
let body = try JSONDecoder().decode([String:String].self,from:v3.httpBody!)
precondition(body == ["username":"user","password":"p+&"])

var upload = Upload()
let header = Data("POST /test HTTP/1.1\r\nContent-Length: \(data.count)\r\n\r\n".utf8)
let partial = try upload.append(header,token:"test")
precondition(partial == nil)
let result = try upload.append(data,token:"test")
precondition(result?.count == 2)
for invalid in [header, Data("POST /other HTTP/1.1\r\nContent-Length: 1048577\r\n\r\n".utf8)] {
    var bad = Upload()
    do { _ = try bad.append(invalid,token:"other"); fatalError("accepted invalid upload") }
    catch PairError.invalid {}
}

let key = String(repeating:"A",count:43)
let prefix = "xuimac1:ABC123:1:2:\(key):"
let frame = prefix + String(repeating:"z",count:500)
var collector = Collector()
for _ in 1...2 {
    let incomplete = try collector.scan(frame)
    precondition(incomplete == nil && collector.received == 1)
}
for invalid in [frame + "X", "xuim1:old", prefix+"B", frame.replacingOccurrences(of:"ABC123",with:"ABC999"),
                "xuimac1:ABC123:2:2:\(key):AAAA"] {
    var copy = collector
    do { _ = try copy.scan(invalid); fatalError("accepted invalid QR") } catch {}
}
let request = Invite(ip:"192.168.1.5",port:55555,token:String(repeating:"a",count:32),pin:String(repeating:"0",count:64))
for code in [request.qr, frame] {
    guard let picture = qrImage(code), codes(VNImageRequestHandler(cgImage:picture)) == [code]
    else { print("QR generation or recognition failed"); exit(1) }
}
print("OK: QR images, frames, HTTPS payloads, panel URLs and login requests")
