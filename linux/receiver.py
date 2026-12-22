"""One invitation, one upload. Acknowledge only after storage succeeds."""
import datetime
import ipaddress
import os
import secrets
import socket
import ssl
import tempfile
import threading
import time
from contextlib import contextmanager

import psutil
from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

from transfer import LIMIT, parse


def addresses():
    networks = [ipaddress.ip_network(n) for n in ('10.0.0.0/8', '172.16.0.0/12', '192.168.0.0/16')]
    return [a.address for group in psutil.net_if_addrs().values() for a in group
            if a.family == socket.AF_INET and any(ipaddress.ip_address(a.address) in n for n in networks)]


@contextmanager
def pem_file(data):
    if hasattr(os, 'memfd_create'):
        with os.fdopen(os.memfd_create('xui'), 'wb') as f:
            f.write(data)
            f.flush()
            yield f'/proc/self/fd/{f.fileno()}'
    else:
        with tempfile.NamedTemporaryFile() as f:
            f.write(data)
            f.flush()
            yield f.name


def identity():
    key = ec.generate_private_key(ec.SECP256R1())
    name = x509.Name([x509.NameAttribute(x509.NameOID.COMMON_NAME, 'XUI Manager')])
    now = datetime.datetime.now(datetime.timezone.utc)
    cert = (x509.CertificateBuilder().subject_name(name).issuer_name(name)
            .public_key(key.public_key()).serial_number(x509.random_serial_number())
            .not_valid_before(now - datetime.timedelta(minutes=1))
            .not_valid_after(now + datetime.timedelta(days=1)).sign(key, hashes.SHA256()))
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.minimum_version = ssl.TLSVersion.TLSv1_2
    pem = serialization.Encoding.PEM
    with pem_file(cert.public_bytes(pem) + key.private_bytes(
            pem, serialization.PrivateFormat.PKCS8, serialization.NoEncryption())) as path:
        ctx.load_cert_chain(path)
    return ctx, cert.fingerprint(hashes.SHA256()).hex()


def upload(conn, token, deadline):
    def read(size):
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise TimeoutError()
        conn.settimeout(remaining)
        chunk = conn.recv(size)
        if not chunk:
            raise ValueError()
        return chunk

    buf = bytearray()
    while b'\r\n\r\n' not in buf:
        if len(buf) >= 8192:
            raise ValueError()
        buf.extend(read(8192 - len(buf)))
    head, body = buf.split(b'\r\n\r\n', 1)
    first, *headers = head.decode('ascii').split('\r\n')
    if first != f'POST /{token} HTTP/1.1':
        raise ValueError()
    length = None
    for line in headers:
        name, sep, value = line.partition(':')
        name = name.strip().lower()
        if not sep or name == 'transfer-encoding':
            raise ValueError()
        if name == 'content-length':
            if length is not None or not value.strip().isdigit():
                raise ValueError()
            length = int(value)
    if not length or not len(body) <= length <= LIMIT:
        raise ValueError()
    while len(body) < length:
        body.extend(read(length - len(body)))
    return parse(body)


class Receiver:
    def __init__(self, ip):
        self.context, self.pin = identity()
        self.token = secrets.token_hex(16)
        self.listener = socket.create_server((ip, 0), backlog=4)
        self.listener.settimeout(0.3)
        port = self.listener.getsockname()[1]
        self.qr = f'xuimwifi1:{ip}:{port}:{self.token}:{self.pin}'
        self.deadline = time.monotonic() + 120
        self.done = threading.Event()
        self.saved = False

    def finish(self, saved=False):
        self.saved = saved
        self.done.set()
        self.listener.close()

    def run(self, review):
        with self.listener:
            while not self.done.is_set() and time.monotonic() < self.deadline:
                try:
                    sock, _ = self.listener.accept()
                    with sock:
                        end = min(self.deadline, time.monotonic() + 10)
                        sock.settimeout(5)
                        with self.context.wrap_socket(sock, server_side=True) as conn:
                            panels = upload(conn, self.token, end)
                            if self.done.is_set() or time.monotonic() >= self.deadline:
                                return
                            self.listener.close()
                            review(panels)
                            if self.done.wait(self.deadline - time.monotonic()) and self.saved:
                                conn.sendall(b'HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n')
                            return
                except (OSError, ValueError, TypeError, RecursionError):
                    continue
