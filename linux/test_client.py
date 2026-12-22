import base64
import hashlib
import json
import socket
import ssl
import threading
import unittest
import zlib

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

from receiver import Receiver
from transfer import Collector, LIMIT, parse

ROW = dict(name='Сервер', host='Example.org', port=8443, path='/abc/', version='v3.0',
           username='user', password='p+&', node=False)


def bundle(*rows):
    return json.dumps(dict(format='xuimac1', profiles=rows)).encode()


def frames(data):
    def enc(raw):
        return base64.urlsafe_b64encode(raw).decode().rstrip('=')
    key, nonce = bytes(range(32)), bytes(range(12))
    raw = nonce + AESGCM(key).encrypt(nonce, zlib.compress(data), b'xuim1')
    code = enc(raw)
    return [f'xuimac1:ABC123:{i}:2:{enc(key)}:{part}'
            for i, part in enumerate((code[:55], code[55:]), 1)]


class TransferTests(unittest.TestCase):
    def test_profiles(self):
        node = dict(ROW, host='::1', node=True, password=None)
        a, b = parse(bundle(ROW, ROW, node))
        self.assertEqual(a.url, 'https://example.org:8443/abc/')
        self.assertEqual(b.url, 'https://[::1]:8443/abc/')
        self.assertNotIn(ROW['password'], repr(a))
        for bad in [dict(host='user@host'), dict(path='/../login'), dict(port=True),
                    dict(host='127.1'), dict(password=42), dict(node=1)]:
            with self.assertRaises(ValueError):
                parse(bundle(dict(ROW, **bad)))

    def test_offline(self):
        a, b = frames(bundle(ROW))
        collector = Collector()
        self.assertIsNone(collector.scan(b))
        self.assertIsNone(collector.scan(b))
        for invalid in [a.replace('ABC123', 'DEF456'), b + 'A', a.replace('xuimac1', 'xuim1')]:
            with self.assertRaises(ValueError):
                collector.scan(invalid)
        self.assertEqual(collector.scan(a), parse(bundle(ROW)))

    def test_corruption_and_size(self):
        a, b = frames(bundle(ROW))
        collector = Collector()
        collector.scan(b)
        with self.assertRaises(InvalidTag):
            collector.scan(a[:-1] + ('B' if a[-1] == 'A' else 'A'))
        with self.assertRaises(ValueError):
            collector = Collector()
            for code in frames(b'x' * (LIMIT + 1)):
                collector.scan(code)

    def test_wifi(self):
        for save in (True, False):
            server = Receiver('127.0.0.1')
            self.addCleanup(server.finish)
            reviewed = threading.Event()
            seen = []

            def review(panels):
                seen.extend(panels)
                reviewed.set()

            worker = threading.Thread(target=server.run, args=(review,), daemon=True)
            worker.start()
            _, ip, port, token, pin = server.qr.split(':')
            for path in ('wrong', token):
                sock = socket.create_connection((ip, int(port)), timeout=3)
                with ssl._create_unverified_context().wrap_socket(sock) as conn:
                    self.assertEqual(hashlib.sha256(conn.getpeercert(True)).hexdigest(), pin)
                    data = bundle(ROW)
                    conn.sendall(f'POST /{path} HTTP/1.1\r\nContent-Length: {len(data)}\r\n\r\n'.encode() + data)
                    if path != token:
                        self.assertFalse(conn.recv(1024))
                        self.assertFalse(reviewed.is_set())
                        continue
                    self.assertTrue(reviewed.wait(3))
                    self.assertEqual(seen, parse(data))
                    server.finish(save)
                    self.assertEqual(conn.recv(1024).startswith(b'HTTP/1.1 204'), save)
            worker.join(3)
            self.assertFalse(worker.is_alive())


if __name__ == '__main__':
    unittest.main()
