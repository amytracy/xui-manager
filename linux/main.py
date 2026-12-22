import sys

from PyQt6.QtCore import Qt, QUrl, QLockFile, QStandardPaths
from PyQt6.QtGui import QDesktopServices
from PyQt6.QtWidgets import (QApplication, QDialog, QFormLayout, QHBoxLayout, QLabel,
                             QLineEdit, QListWidget, QListWidgetItem, QMainWindow,
                             QMessageBox, QPushButton, QSplitter, QVBoxLayout, QWidget)

import vault
from browser import Browser
from pairing import Pairing


class Manager(QMainWindow):
    def __init__(self):
        super().__init__()
        self.setWindowTitle('XUI Manager')
        self.resize(1180, 780)
        splitter = QSplitter()
        self.setCentralWidget(splitter)
        side = QWidget()
        left = QVBoxLayout(side)
        self.rows = QListWidget()
        self.rows.currentRowChanged.connect(self.open_panel)
        left.addWidget(self.rows)
        self.add = QPushButton('Добавить по QR')
        self.add.setShortcut('Ctrl+I')
        self.add.clicked.connect(self.pair)
        left.addWidget(self.add)
        splitter.addWidget(side)
        content = QWidget()
        self.right = QVBoxLayout(content)
        self.toolbar = QWidget()
        actions = QHBoxLayout(self.toolbar)
        actions.setContentsMargins(0, 0, 0, 0)
        for label, slot in [('Обновить', self.open_panel), ('Данные входа', self.credentials),
                            ('Открыть в браузере', self.external), ('Забыть', self.forget)]:
            button = QPushButton(label)
            if label == 'Обновить':
                button.setShortcut('Ctrl+R')
            button.clicked.connect(slot)
            actions.addWidget(button)
        self.right.addWidget(self.toolbar)
        self.status = QLabel()
        self.right.addWidget(self.status)
        self.empty = QWidget()
        welcome = QVBoxLayout(self.empty)
        welcome.setAlignment(Qt.AlignmentFlag.AlignCenter)
        title = QLabel('XUI Manager')
        title.setStyleSheet('font-size: 30px; font-weight: bold')
        welcome.addWidget(title)
        self.message = QLabel()
        welcome.addWidget(self.message)
        self.start = QPushButton()
        self.start.clicked.connect(self.start_action)
        welcome.addWidget(self.start)
        self.right.addWidget(self.empty, 1)
        splitter.addWidget(content)
        splitter.setSizes([260, 920])
        self.browser = None
        self.load()

    def load(self):
        try:
            self.panels = vault.access()
            self.locked = False
        except Exception:
            self.panels = []
            self.locked = True
        self.add.setEnabled(not self.locked)
        self.start.setText('Повторить' if self.locked else 'Войти по QR-коду')
        self.message.setText('Разблокируйте системное хранилище Secret Service.' if self.locked
                             else 'Подключите панели с Android. Телефон сохранит доступ.')
        self.refresh()

    def start_action(self):
        self.load() if self.locked else self.pair()

    def pair(self):
        dialog = Pairing(self)
        dialog.exec()
        dialog.deleteLater()

    def merge(self, incoming, remove=False):
        urls = {p.url for p in incoming}
        updated = ([] if remove else incoming) + [p for p in self.panels if p.url not in urls]
        try:
            vault.access(updated)
        except Exception:
            QMessageBox.warning(self, 'XUI Manager', 'Не удалось изменить системное хранилище.')
            return False
        self.panels = updated
        self.refresh()
        return True

    def refresh(self):
        self.rows.blockSignals(True)
        self.rows.clear()
        selected = 0
        for node in (False, True):
            group = [p for p in self.panels if p.node == node]
            if group:
                header = QListWidgetItem('НОДЫ' if node else 'СЕРВЕРЫ', self.rows)
                header.setFlags(Qt.ItemFlag.NoItemFlags)
                for panel in group:
                    item = QListWidgetItem(f'{panel.name}\n{panel.host}:{panel.port}', self.rows)
                    item.setData(Qt.ItemDataRole.UserRole, panel)
                    if panel == self.panels[0]:
                        selected = self.rows.row(item)
        self.rows.setCurrentRow(selected)
        self.rows.blockSignals(False)
        self.open_panel()

    def open_panel(self):
        if self.browser:
            self.browser.stop()
            self.browser.hide()
            self.browser.deleteLater()
            self.browser = None
        item = self.rows.currentItem()
        self.panel = item.data(Qt.ItemDataRole.UserRole) if item else None
        self.status.clear()
        self.toolbar.setVisible(bool(self.panel))
        self.empty.setVisible(not self.panel)
        if self.panel:
            self.browser = Browser(self.panel, self.status, self)
            self.right.addWidget(self.browser, 1)

    def external(self):
        if not QDesktopServices.openUrl(QUrl(self.panel.url)):
            QMessageBox.warning(self, 'XUI Manager', 'Не удалось открыть браузер.')

    def credentials(self):
        dialog = QDialog(self)
        dialog.setWindowTitle('Данные входа')
        dialog.setMinimumWidth(420)
        form = QFormLayout(dialog)
        for label, value in [('Адрес', self.panel.url), ('Логин', self.panel.username),
                             ('Пароль', self.panel.password or '')]:
            line = QLineEdit(value)
            line.setReadOnly(True)
            form.addRow(label, line)
        line.setEchoMode(QLineEdit.EchoMode.Password)
        line.setPlaceholderText('Пароль не сохранён')
        reveal = QPushButton('Показать пароль')
        reveal.setCheckable(True)
        reveal.toggled.connect(lambda checked: line.setEchoMode(
            QLineEdit.EchoMode.Normal if checked else QLineEdit.EchoMode.Password))
        form.addRow(reveal)
        dialog.exec()
        dialog.deleteLater()

    def forget(self):
        if QMessageBox.question(self, 'Забыть панель?',
                                'Удалить профиль только с этого компьютера?',
                                defaultButton=QMessageBox.StandardButton.No) == QMessageBox.StandardButton.Yes:
            self.merge([self.panel], remove=True)


if __name__ == '__main__':
    app = QApplication(sys.argv[:1])
    app.setApplicationName('XUI Manager')
    runtime = QStandardPaths.writableLocation(QStandardPaths.StandardLocation.RuntimeLocation)
    lock = QLockFile(runtime + '/xui-manager.lock')
    lock.setStaleLockTime(0)
    if not lock.tryLock():
        sys.exit('Не удалось получить блокировку. Возможно, XUI Manager уже запущен.')
    window = Manager()
    window.show()
    sys.exit(app.exec())
