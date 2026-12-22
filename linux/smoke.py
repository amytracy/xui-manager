"""Offscreen desktop smoke test without real credentials, camera or outbound requests."""
from unittest.mock import patch

from PyQt6.QtMultimedia import QVideoFrame
from PyQt6.QtCore import QUrl, QEvent, QEventLoop, QTimer

import main
import pairing
from test_client import ROW, bundle, frames

app = main.QApplication(['xui-test'])
with patch.object(main.vault, 'access', return_value=[]) as vault, \
        patch.object(main.Browser, 'request') as request:
    window = main.Manager()
    window.show()
    dialog = pairing.Pairing(window)
    dialog.show()
    for code in frames(bundle(ROW)):
        dialog.last_frame = 0
        dialog.frame(QVideoFrame(pairing.picture(code).toImage()))
    assert dialog.rows.count() == 1
    dialog.confirm()
    assert window.panel.url == 'https://example.org:8443/abc/'
    assert window.browser.profile.isOffTheRecord()
    request.assert_called_once_with('csrf-token')
    page = window.browser.page()
    assert page.acceptNavigationRequest(QUrl(window.panel.url), None, True)
    assert not page.acceptNavigationRequest(QUrl('https://example.org/'), None, True)
    assert not page.acceptNavigationRequest(QUrl('http://example.org:8443'), None, True)
    loop = QEventLoop()
    loaded = []
    page.loadFinished.connect(lambda ok: (loaded.append(ok), loop.quit()))
    QTimer.singleShot(10000, loop.quit)
    # setHtml uses a data: URL, blocked by the application's HTTPS-only policy.
    with patch.object(type(page), 'acceptNavigationRequest',
                      lambda self, url, *_: url.scheme() == 'data'):
        page.setHtml('<title>Test panel</title><p>OK</p>')
        loop.exec()
    assert loaded == [True] and page.title() == 'Test panel'
    window.merge([window.panel], remove=True)
    vault.assert_called_with([])
    assert window.panel is None
    window.close()
    app.sendPostedEvents(None, QEvent.Type.DeferredDelete)
print('OK: QR images, review, private WebEngine profile, navigation and deletion')
