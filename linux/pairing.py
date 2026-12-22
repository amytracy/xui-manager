import threading
import time
import zlib

import qrcode
import zxingcpp
from cryptography.exceptions import InvalidTag
from PIL import Image
from PyQt6.QtCore import Qt, QTimer, pyqtSignal
from PyQt6.QtGui import QImage, QPixmap
from PyQt6.QtMultimedia import QCamera, QMediaCaptureSession, QMediaDevices, QVideoSink
from PyQt6.QtWidgets import (QComboBox, QDialog, QLabel, QListWidget, QPushButton,
                             QVBoxLayout)

from receiver import addresses, Receiver
from transfer import Collector


def picture(code):
    qr = qrcode.QRCode(box_size=6)
    qr.add_data(code)
    img = qr.make_image().convert('RGB')
    return QPixmap.fromImage(QImage(img.tobytes(), *img.size, 3 * img.width,
                                    QImage.Format.Format_RGB888).copy())


class Pairing(QDialog):
    incoming = pyqtSignal(list)

    def __init__(self, parent):
        super().__init__(parent)
        self.setWindowTitle('Добавить панели с Android')
        self.setMinimumWidth(480)
        self.receiver = self.camera = None
        self.last_frame = 0
        self.pending = []
        self.collector = Collector()
        self.timer = QTimer(self)
        self.timer.timeout.connect(self.tick)
        self.incoming.connect(self.review)
        layout = QVBoxLayout(self)
        self.note = QLabel('На телефоне откройте «Ещё» → «Перенести на ПК».\n'
                           'Выберите панели и способ передачи.')
        self.note.setTextFormat(Qt.TextFormat.PlainText)
        self.ip = QComboBox()
        self.ip.addItems(addresses())
        self.wifi = QPushButton('Показать QR для Wi-Fi')
        if not self.ip.count():
            self.ip.addItem('Нет локального IPv4-адреса')
            self.wifi.setEnabled(False)
        self.wifi.clicked.connect(self.listen)
        self.scan = QPushButton('Сканировать экран телефона без сети')
        self.scan.clicked.connect(self.start_camera)
        self.preview = QLabel()
        self.preview.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.countdown = QLabel()
        self.rows = QListWidget()
        self.save = QPushButton('Сохранить')
        self.save.clicked.connect(self.confirm)
        cancel = QPushButton('Отмена')
        cancel.clicked.connect(self.reject)
        for widget in (self.note, self.ip, self.wifi, self.scan, self.preview,
                       self.countdown, self.rows, self.save, cancel):
            layout.addWidget(widget)
        self.rows.hide()
        self.save.hide()

    def hide_choices(self):
        for widget in (self.ip, self.wifi, self.scan):
            widget.hide()

    def listen(self):
        try:
            self.receiver = Receiver(self.ip.currentText())
        except OSError:
            self.note.setText('Не удалось открыть порт. Проверьте адрес сети.')
            return
        self.hide_choices()
        self.note.setText('Сканируйте QR телефоном. Сверьте код на обоих устройствах.\n'
                          'Код проверки  ' + self.receiver.pin[:8].upper())
        self.preview.setPixmap(picture(self.receiver.qr))
        self.timer.start(500)
        self.tick()
        threading.Thread(target=self.receiver.run, args=(self.incoming.emit,), daemon=True).start()

    def tick(self):
        left = self.receiver.deadline - time.monotonic()
        if left <= 0:
            self.receiver.finish()
            self.timer.stop()
            self.preview.clear()
            self.rows.hide()
            self.save.hide()
            self.countdown.clear()
            self.note.setText('Запрос истёк. Закройте окно и повторите привязку.')
        else:
            self.countdown.setText(f'Осталось {int(left) + 1} с')

    def start_camera(self):
        device = QMediaDevices.defaultVideoInput()
        if device.isNull():
            self.note.setText('Камера недоступна. Попробуйте передачу по Wi-Fi.')
            return
        self.hide_choices()
        self.note.setText('Покажите камере серию QR с телефона.')
        self.camera = QCamera(device, self)
        self.capture = QMediaCaptureSession(self)
        self.capture.setCamera(self.camera)
        self.sink = QVideoSink(self)
        self.capture.setVideoSink(self.sink)
        self.sink.videoFrameChanged.connect(self.frame)
        self.camera.errorOccurred.connect(
            lambda *_: self.note.setText('Проверьте доступ к камере и повторите попытку.'))
        self.camera.start()

    def frame(self, frame):
        if self.pending or not self.isVisible() or time.monotonic() - self.last_frame < .15:
            return
        self.last_frame = time.monotonic()
        img = frame.toImage()
        if img.isNull():
            return
        self.preview.setPixmap(QPixmap.fromImage(img.scaled(
            560, 380, Qt.AspectRatioMode.KeepAspectRatio)))
        gray = img.convertToFormat(QImage.Format.Format_Grayscale8)
        pixels = Image.frombytes('L', (gray.width(), gray.height()),
                                 gray.constBits().asstring(gray.sizeInBytes()),
                                 'raw', 'L', gray.bytesPerLine())
        try:
            for qr in zxingcpp.read_barcodes(pixels, formats=zxingcpp.BarcodeFormat.QRCode):
                panels = self.collector.scan(qr.text)
                if panels:
                    self.review(panels)
                    return
                self.note.setText(f'Получено кадров {len(self.collector.parts)} '
                                  f'из {self.collector.session[1]}')
        except (InvalidTag, ValueError, TypeError, RecursionError, zlib.error, RuntimeError):
            self.note.setText('Не удалось прочитать серию. Покажите QR одной передачи.')
            self.collector = Collector()

    def review(self, panels):
        if not self.isVisible() or (self.receiver and self.receiver.done.is_set()):
            return
        self.pending = panels
        if self.camera:
            self.camera.stop()
        self.preview.clear()
        self.note.setText('Проверьте адреса панелей. Совпадающие профили обновятся.')
        self.rows.addItems([p.url for p in panels])
        self.rows.show()
        self.save.show()

    def confirm(self):
        if self.receiver and time.monotonic() >= self.receiver.deadline:
            return self.tick()
        if self.parent().merge(self.pending):
            self.accept()

    def done(self, result):
        self.timer.stop()
        if self.camera:
            self.camera.stop()
        if self.receiver:
            self.receiver.finish(result == QDialog.DialogCode.Accepted)
        super().done(result)
