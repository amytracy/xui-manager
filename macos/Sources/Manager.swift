import SwiftUI

// Use the property wrapper on Command Line Tools installations without SwiftUIMacros.
typealias ViewState<Value> = SwiftUI.State<Value>

@main
struct Manager: App {
    var body: some Scene {
        Window("XUI Manager", id:"manager") {
            Home().frame(minWidth:860, minHeight:610)
        }
        .defaultSize(width:1180, height:780)
    }
}

struct Home: View {
    @ViewState private var panels: [Panel] = []
    @ViewState private var selected: String?
    @ViewState private var importing = false
    @ViewState private var deleting = false
    @ViewState private var locked = false
    @ViewState private var error = false
    @ViewState private var revision = UUID()
    private var current: Panel? { panels.first { $0.id == selected } }

    private func load() {
        do {
            panels = try Vault.load()
            selected = panels.first?.id
            locked = false
        } catch { locked = true }
    }

    private func save(_ incoming: [Panel], removing: Bool = false) -> Bool {
        let ids = Set(incoming.map(\.id))
        let updated = (removing ? [] : incoming) + panels.filter { !ids.contains($0.id) }
        do { try Vault.save(updated) }
        catch { return false }
        panels = updated
        selected = panels.first?.id
        revision = UUID()
        return true
    }

    var body: some View {
        NavigationSplitView {
            List(selection:$selected) {
                ForEach([false,true], id:\.self) { node in
                    let group = panels.filter { $0.node == node }
                    if !group.isEmpty {
                        Section(node ? "Ноды" : "Серверы") {
                            ForEach(group) { panel in
                                Label {
                                    VStack(alignment:.leading, spacing:3) {
                                        Text(panel.name).fontWeight(.medium)
                                        Text(panel.address).font(.caption).foregroundStyle(.secondary)
                                    }
                                } icon: { Image(systemName:node ? "network" : "server.rack") }
                                .padding(.vertical,4).tag(panel.id)
                            }
                        }
                    }
                }
            }
            .navigationSplitViewColumnWidth(min:190, ideal:240, max:360)
            .safeAreaInset(edge:.bottom) {
                Button { importing = true } label: { Label("Добавить по QR", systemImage:"qrcode.viewfinder") }
                    .disabled(locked).keyboardShortcut("i").padding()
            }
        } detail: {
            if let current {
                Workspace(panel:current, deleting:$deleting).id(revision.uuidString + current.id)
            } else {
                VStack(spacing:16) {
                    Image(systemName:locked ? "lock" : "server.rack")
                        .font(.system(size:60)).foregroundStyle(.teal)
                    Text(locked ? "Связка ключей недоступна" : "XUI Manager").font(.largeTitle.bold())
                    Text(locked ? "Разрешите чтение сохранённых панелей." :
                        "Подключите панели с Android. Телефон сохранит доступ.")
                        .foregroundStyle(.secondary)
                    Button(locked ? "Повторить" : "Войти по QR-коду") {
                        if locked { load() } else { importing = true }
                    }.buttonStyle(.borderedProminent).controlSize(.large)
                }
            }
        }
        .onAppear { load() }
        .sheet(isPresented:$importing) { PairSheet { save($0) } }
        .alert("Забыть панель на этом Mac?", isPresented:$deleting) {
            Button("Отмена", role:.cancel) {}
            Button("Забыть", role:.destructive) {
                if let current, !save([current], removing:true) { error = true }
            }
        } message: { Text("Сервер и доступ с телефона сохранятся.") }
        .alert("Не удалось изменить Связку ключей.", isPresented:$error) { Button("OK") {} }
    }
}

struct Workspace: View {
    let panel: Panel
    @Binding var deleting: Bool
    @ViewState private var loading = true
    @ViewState private var status = ""
    @ViewState private var attempt = UUID()
    @ViewState private var showingLogin = false
    @ViewState private var browserError = false

    var body: some View {
        VStack(spacing:0) {
            HStack(spacing:12) {
                Spacer()
                Button {
                    showingLogin = true
                } label: { Label("Данные входа", systemImage:"key") }
                .popover(isPresented:$showingLogin, arrowEdge:.bottom) {
                    PanelCredentials(panel:panel)
                }
                Button {
                    guard let url = panel.endpoint, NSWorkspace.shared.open(url) else {
                        browserError = true
                        return
                    }
                } label: { Label("Открыть в браузере", systemImage:"safari") }
                .alert("Не удалось открыть браузер.", isPresented:$browserError) { Button("OK") {} }
            }
            .padding(.horizontal,16).padding(.vertical,10)
            Divider()
            if !status.isEmpty { Text(status).foregroundStyle(.secondary).padding(10) }
            Browser(panel:panel, status:$status, loading:$loading).id(attempt)
                .overlay {
                    if loading {
                        ProgressView("Подключение…").padding()
                            .background(.regularMaterial, in:RoundedRectangle(cornerRadius:12))
                    }
                }
        }
        .navigationTitle(panel.name)
        .navigationSubtitle("\(panel.address)  ·  3x-ui \(panel.version)")
        .toolbar {
            Button {
                status = ""
                loading = true
                attempt = UUID()
            } label: { Label("Войти заново", systemImage:"arrow.clockwise") }
            .help("Войти заново").keyboardShortcut("r")
            Button { deleting = true } label: { Label("Забыть на Mac", systemImage:"trash") }
                .help("Забыть на Mac")
        }
    }
}

private struct PanelCredentials: View {
    let panel: Panel
    @ViewState private var revealed = false
    @Environment(\.scenePhase) private var phase

    var body: some View {
        VStack(alignment:.leading, spacing:12) {
            Text("Вход в панель").font(.headline)
            Text(panel.address).foregroundStyle(.secondary).textSelection(.enabled)
            Divider()
            Text("Логин").font(.caption).foregroundStyle(.secondary)
            Text(panel.username).monospaced().textSelection(.enabled)
            Text("Пароль").font(.caption).foregroundStyle(.secondary)
            if let password = panel.password, !password.isEmpty {
                HStack {
                    if revealed {
                        Text(password).monospaced().textSelection(.enabled).privacySensitive()
                    } else {
                        Text("••••••••••••")
                    }
                    Spacer()
                    Button(revealed ? "Скрыть" : "Показать") { revealed.toggle() }
                }
            } else {
                Text("Пароль не сохранён. Повторите импорт с телефона.")
            }
        }
        .padding(18).frame(width:360)
        .onChange(of:phase) { value in if value != .active { revealed = false } }
        .onDisappear { revealed = false }
    }
}
