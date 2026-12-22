import SwiftUI

struct PairSheet: View {
    let save: ([Panel]) -> Bool
    @Environment(\.dismiss) private var dismiss
    @ViewState private var collector = Collector()
    @ViewState private var pending: [Panel] = []
    @ViewState private var message = ""
    @ViewState private var receiver: Receiver?
    @ViewState private var invite: Invite?
    @ViewState private var image: CGImage?
    @ViewState private var camera = false
    @ViewState private var addresses = [String]()
    @ViewState private var address = ""

    private func reset() {
        receiver?.stop()
        receiver = nil
        camera = false
        collector = Collector()
        invite = nil
        image = nil
        pending = []
        message = ""
        addresses = localAddresses()
        address = addresses.first ?? ""
    }

    private func startWifi() {
        let server = Receiver()
        receiver = server
        message = ""
        server.start(ip:address) { event in
            switch event {
            case .ready(let request):
                invite = request
                image = qrImage(request.qr)
                if image == nil { reset(); message = "Не удалось создать QR-код." }
            case .review(let incoming):
                pending = incoming
                image = nil
                invite = nil
            case .failed:
                reset()
                message = "Приём завершён. Проверьте доступ к локальной сети и создайте новый QR."
            }
        }
    }

    private func scan(_ code: String?) {
        guard camera, pending.isEmpty else { return }
        guard let code else {
            reset()
            message = "Камера недоступна. Разрешите доступ в настройках macOS или выберите Wi-Fi."
            return
        }
        do {
            pending = try collector.scan(code) ?? []
            message = ""
            if !pending.isEmpty { collector = Collector(); camera = false }
        } catch PairError.mixed { message = "Это другой набор QR. Начните заново." }
        catch PairError.invalid { message = "На телефоне откройте «Перенести на ПК»." }
        catch { message = "Данные повреждены. Повторите сканирование."; collector = Collector() }
    }

    var body: some View {
        VStack(spacing:16) {
            Text("Подключить панели").font(.title.bold())
            if !pending.isEmpty {
                Text("Сверьте адреса. Совпадающие профили обновятся. Пароли сохранятся в Связке ключей.")
                List(pending) { panel in
                    VStack(alignment:.leading) {
                        Text(panel.name).bold()
                        Text(panel.address).monospaced().textSelection(.enabled)
                    }
                }.frame(height:230)
            } else if camera {
                Text("На Android нажмите «Показать QR без сети». Поднесите экран телефона к камере Mac.")
                Camera(result:scan).frame(width:450,height:290).background(.black)
                    .clipShape(RoundedRectangle(cornerRadius:14))
                if collector.total > 0 {
                    ProgressView("Получено \(collector.received) из \(collector.total)",
                                 value:Double(collector.received), total:Double(collector.total))
                }
            } else if receiver != nil {
                if let invite, let image {
                    Text("В общей сети Wi-Fi отсканируйте QR с телефона. Сверьте код и подтвердите отправку в течение двух минут.")
                    Image(decorative:image,scale:1).interpolation(.none).resizable().frame(width:290,height:290)
                    Text("\(invite.ip)   ·   \(invite.pin.prefix(8).uppercased())").font(.title3.monospaced().bold())
                } else { ProgressView("Подготовка защищённого соединения…") }
            } else {
                Text("На Android откройте «Ещё» → «Перенести на ПК» и выберите панели.")
                GroupBox {
                    VStack(spacing:10) {
                        Label("В общей сети",systemImage:"wifi").font(.headline)
                        if addresses.isEmpty {
                            Text("Подключитесь к локальной сети Wi-Fi.").foregroundStyle(.secondary)
                            Button("Проверить сеть",action:reset)
                        } else {
                            if addresses.count > 1 {
                                Picker("Адрес Mac", selection:$address) {
                                    ForEach(addresses,id:\.self) { Text($0) }
                                }
                            }
                            Button("Показать QR для Wi-Fi",action:startWifi).buttonStyle(.borderedProminent)
                        }
                    }.frame(maxWidth:.infinity).padding()
                }
                GroupBox {
                    VStack(spacing:10) {
                        Label("Без сети",systemImage:"camera").font(.headline)
                        Button("Сканировать экран телефона") { message = ""; camera = true }
                    }.frame(maxWidth:.infinity).padding()
                }
            }
            if !message.isEmpty { Text(message).foregroundStyle(.orange).fixedSize(horizontal:false,vertical:true) }
            HStack {
                Button("Отмена") { reset(); dismiss() }.keyboardShortcut(.cancelAction)
                Spacer()
                if camera || receiver != nil || !pending.isEmpty { Button("Начать заново",action:reset) }
                if !pending.isEmpty {
                    Button("Сохранить и войти") {
                        if save(pending) {
                            receiver?.stop(saved:true)
                            dismiss()
                        } else { message = "Не удалось сохранить данные в Связке ключей." }
                    }.buttonStyle(.borderedProminent)
                }
            }
        }
        .multilineTextAlignment(.center).padding(24).frame(width:510)
        .onAppear(perform:reset)
        .onDisappear { receiver?.stop() }
    }
}
