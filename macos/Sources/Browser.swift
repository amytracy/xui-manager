import SwiftUI
import WebKit

struct Browser: NSViewRepresentable {
    let panel: Panel
    @Binding var status: String
    @Binding var loading: Bool

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeNSView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .nonPersistent()
        let view = WKWebView(frame:.zero, configuration:config)
        let coordinator = context.coordinator
        view.navigationDelegate = coordinator
        coordinator.login = Task { @MainActor in
            guard let base = panel.endpoint else { return }
            let cookies = (try? await panel.signIn()) ?? []
            guard !Task.isCancelled else { return }
            for cookie in cookies {
                await config.websiteDataStore.httpCookieStore.setCookie(cookie)
            }
            guard !Task.isCancelled else { return }
            if cookies.isEmpty { status = "Автовход недоступен. Войдите через форму панели." }
            let target = cookies.isEmpty ? base : base.appendingPathComponent("panel/")
            view.load(URLRequest(url:target))
        }
        return view
    }

    func updateNSView(_ view: WKWebView, context: Context) {}

    static func dismantleNSView(_ view: WKWebView, coordinator: Coordinator) {
        coordinator.login?.cancel()
        view.navigationDelegate = nil
        view.stopLoading()
    }

    final class Coordinator: NSObject, WKNavigationDelegate {
        let owner: Browser
        var login: Task<Void,Never>?
        init(_ owner: Browser) { self.owner = owner }

        func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction,
                     decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
            guard let origin = owner.panel.endpoint, let url = action.request.url,
                  url.scheme == "https", url.host == origin.host,
                  (url.port ?? 443) == (origin.port ?? 443) else {
                decisionHandler(.cancel)
                return
            }
            decisionHandler(.allow)
        }

        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
            owner.loading = false
            if let base = owner.panel.endpoint, webView.url?.path.hasPrefix(base.appendingPathComponent("panel").path) == true {
                owner.status = ""
            }
        }

        func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
            failed(error)
        }

        func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
            failed(error)
        }

        private func failed(_ error: Error) {
            guard (error as NSError).code != NSURLErrorCancelled else { return }
            owner.loading = false
            owner.status = "Профиль сохранён. Проверьте сеть и HTTPS-сертификат, затем нажмите ⌘R."
        }
    }
}
