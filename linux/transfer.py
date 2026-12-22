"""Wire formats shared with Android MacPairing.kt and TransferCodec.kt."""
import base64
import ipaddress
import json
import re
import zlib
from dataclasses import dataclass, field
from urllib.parse import quote

from cryptography.hazmat.primitives.ciphers.aead import AESGCM

LIMIT = 1 << 20


@dataclass(frozen=True)
class Panel:
    name: str
    host: str
    port: int
    path: str
    version: str
    username: str
    node: bool
    password: str = field(default=None, repr=False)

    def __post_init__(self):
        if not all(isinstance(s, str) for s in (
                self.name, self.host, self.path, self.version, self.username)):
            raise ValueError()
        if self.password is not None and not isinstance(self.password, str):
            raise ValueError()
        if type(self.node) != bool or type(self.port) != int or not 1 <= self.port <= 65535:
            raise ValueError()
        if ':' in self.host:
            ipaddress.IPv6Address(self.host)
            if '%' in self.host:
                raise ValueError()
        elif len(self.host) > 253 or not all(
                re.fullmatch(r'[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?', label)
                for label in self.host.split('.')):
            raise ValueError()
        elif re.fullmatch(r'[0-9.]+', self.host):
            ipaddress.IPv4Address(self.host)
        if '\\' in self.path or {'.', '..'}.intersection(self.path.split('/')):
            raise ValueError()

    @property
    def url(self):
        host = f'[{ipaddress.IPv6Address(self.host)}]' if ':' in self.host else self.host.lower()
        path = ''.join(quote(s, safe='') + '/' for s in self.path.split('/') if s)
        return f'https://{host}:{self.port}/{path}'


def parse(data):
    if len(data) > LIMIT:
        raise ValueError()
    bundle = json.loads(data.decode())
    if not isinstance(bundle, dict) or bundle.get('format') != 'xuimac1':
        raise ValueError()
    rows = bundle.get('profiles')
    if not isinstance(rows, list) or not rows:
        raise ValueError()
    panels = {}
    for row in rows:
        panel = Panel(**row)
        panels.setdefault(panel.url, panel)
    return list(panels.values())


def decode(value):
    return base64.urlsafe_b64decode(value + '=' * (-len(value) % 4))


class Collector:
    def __init__(self):
        self.parts = {}
        self.session = None

    def scan(self, code):
        match = re.fullmatch(
            r'xuimac1:([A-Z0-9]{6}):([1-9][0-9]{0,2}):([1-9][0-9]{0,2}):'
            r'([A-Za-z0-9_-]{43}):([A-Za-z0-9_-]{1,500})', code)
        if not match:
            raise ValueError()
        tag, index, count, key, part = match.groups()
        index, count = int(index), int(count)
        session = (tag, count, key)
        if index > count or self.session not in (None, session) or self.parts.get(index, part) != part:
            raise ValueError()
        self.session = session
        self.parts[index] = part
        if len(self.parts) < count:
            return None
        raw = decode(''.join(self.parts[i] for i in range(1, count + 1)))
        compressed = AESGCM(decode(key)).decrypt(raw[:12], raw[12:], b'xuim1')
        stream = zlib.decompressobj()
        data = stream.decompress(compressed, LIMIT + 1)
        if not stream.eof or stream.unused_data:
            raise ValueError()
        return parse(data)
