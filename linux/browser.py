import json
import re
from urllib.parse import urlencode

from PyQt6.QtCore import QByteArray, QUrl
from PyQt6.QtNetwork import QNetworkAccessManager, QNetworkRequest
from PyQt6.QtWebEngineCore import QWebEnginePage, QWebEngineProfile
from PyQt6.QtWebEngineWidgets import QWebEngineView


class Page(QWebEnginePage):
    def acceptNavigationRequest(self, url, kind, main):
        return (url.scheme() == 'https' and url.host() == self.base.host()
                and url.port(443) == self.base.port(443) and not url.userInfo())


class Browser(QWebEngineView):
    def __init__(self, panel, status, parent):
        super().__init__(parent)
        self.panel = panel
        self.status = status
        # Qt destroys children in insertion order. The page must go first.
        self.profile = QWebEngineProfile()
        page = Page(self.profile, self)
        self.profile.setParent(self)
        page.base = QUrl(panel.url)
        self.setPage(page)
        self.loadFinished.connect(self.loaded)
        self.network = QNetworkAccessManager(self)
        version = re.match(r'[vV]?(\d{1,4})', panel.version)
        major = int(version[1]) if version else 0
        status.setText('Подключение…')
        if not panel.password or major < 2:
            self.manual()
        elif major >= 3:
            self.request('csrf-token')
        else:
            self.request('login')

    def request(self, route, token=None):
        req = QNetworkRequest(QUrl(self.panel.url + route))
        req.setTransferTimeout(15000)
        req.setAttribute(QNetworkRequest.Attribute.RedirectPolicyAttribute,
                         QNetworkRequest.RedirectPolicy.ManualRedirectPolicy)
        if route == 'csrf-token':
            reply = self.network.get(req)
        else:
            fields = dict(username=self.panel.username, password=self.panel.password)
            if token:
                req.setRawHeader(b'X-CSRF-Token', token.encode())
                req.setRawHeader(b'Content-Type', b'application/json')
                body = json.dumps(fields).encode()
            else:
                req.setRawHeader(b'Content-Type', b'application/x-www-form-urlencoded')
                body = urlencode(fields).encode()
            reply = self.network.post(req, QByteArray(body))
        reply.finished.connect(lambda: self.received(route, reply))

    def received(self, route, reply):
        reply.deleteLater()
        code = reply.attribute(QNetworkRequest.Attribute.HttpStatusCodeAttribute)
        if not code or not 200 <= code < 300:
            return self.manual()
        try:
            result = json.loads(bytes(reply.readAll()))
            if result['success'] is not True:
                return self.manual()
            if route == 'csrf-token':
                token = result['obj']
                if not isinstance(token, str) or not re.fullmatch('[!-~]+', token):
                    return self.manual()
                return self.request('login', token)
        except (ValueError, KeyError, TypeError, RecursionError):
            return self.manual()
        target = QUrl(self.panel.url + 'panel/')
        cookies = self.network.cookieJar().cookiesForUrl(target)
        if not cookies:
            return self.manual()
        store = self.profile.cookieStore()
        for cookie in cookies:
            store.setCookie(cookie, target)
        self.load(target)

    def manual(self):
        self.status.setText('Войдите через форму панели.')
        self.load(QUrl(self.panel.url))

    def loaded(self, ok):
        if not ok:
            self.status.setText('Проверьте сеть и HTTPS-сертификат. Повторить — Ctrl+R.')
        elif self.url().path().startswith(self.page().base.path() + 'panel/'):
            self.status.clear()
