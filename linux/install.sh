#!/bin/sh
set -eu
cd "$(dirname "$0")"
base="${XDG_DATA_HOME:-$HOME/.local/share}"
dest="$base/xui-manager"
mkdir -p "$dest" "$base/applications" "$HOME/.local/bin"
python3 -m venv "$dest/venv"
"$dest/venv/bin/python" -m pip install -r requirements.txt
install -m 644 main.py browser.py pairing.py receiver.py transfer.py vault.py "$dest/"
cat > "$HOME/.local/bin/xui-manager" <<'LAUNCH'
#!/bin/sh
dest="${XDG_DATA_HOME:-$HOME/.local/share}/xui-manager"
exec "$dest/venv/bin/python" "$dest/main.py"
LAUNCH
chmod 755 "$HOME/.local/bin/xui-manager"
cat > "$base/applications/xui-manager.desktop" <<DESKTOP
[Desktop Entry]
Type=Application
Name=XUI Manager
Comment=Управление панелями 3x-ui
Exec="$HOME/.local/bin/xui-manager"
Icon=network-server
Terminal=false
Categories=Network;Utility;
DESKTOP
echo "XUI Manager установлен. Запуск из меню приложений или $HOME/.local/bin/xui-manager"
