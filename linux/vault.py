import json
from dataclasses import asdict

import secretstorage

from transfer import Panel

ATTRS = {'application': 'dev.autorasqr.xuimanager.linux', 'account': 'PairedPanels'}


def access(updated=None):
    with secretstorage.dbus_init() as bus:
        collection = secretstorage.get_default_collection(bus)
        if collection.is_locked() and collection.unlock():
            raise RuntimeError('Locked')
        items = list(collection.search_items(ATTRS))
        if len(items) > 1:
            raise RuntimeError('Ambiguous vault')
        if updated is None:
            if not items:
                return []
            rows = json.loads(items[0].get_secret())
            # Stored profiles can span multiple 1 MiB transfers.
            if not isinstance(rows, list) or not rows:
                raise ValueError()
            return [Panel(**row) for row in rows]
        if updated:
            data = json.dumps([asdict(p) for p in updated], ensure_ascii=False).encode()
            collection.create_item('XUI Manager', ATTRS, data, replace=True)
        elif items:
            items[0].delete()
