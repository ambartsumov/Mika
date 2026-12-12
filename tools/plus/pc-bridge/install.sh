#!/usr/bin/env bash
# Installs the Mika PC bridge as a background service (systemd user unit on Linux, LaunchAgent on macOS).
# Usage: ./install.sh                 — install/update and start (screen, keyboard, mouse, terminal)
#        MIKA_PC_SHELL=0 ./install.sh — same without the terminal
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
dest="$HOME/.local/share/mika-pc"
mkdir -p "$dest"
cp "$here/mika_pc.py" "$here/pc_input.py" "$here/pc_commands.py" "$here/requirements.txt" "$dest/"
if command -v uv >/dev/null; then
  uv venv -q --allow-existing "$dest/venv"
  uv pip install -q --python "$dest/venv/bin/python" -r "$dest/requirements.txt"
else
  python3 -m venv "$dest/venv"
  "$dest/venv/bin/pip" install -q -r "$dest/requirements.txt"
fi
shell="${MIKA_PC_SHELL:-1}"
if [ "$(uname)" = Darwin ]; then
  plist="$HOME/Library/LaunchAgents/com.mika.pc.plist"
  cat > "$plist" <<PL
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>Label</key><string>com.mika.pc</string>
  <key>ProgramArguments</key><array><string>$dest/venv/bin/python</string><string>$dest/mika_pc.py</string></array>
  <key>EnvironmentVariables</key><dict><key>MIKA_PC_SHELL</key><string>$shell</string>
    <key>PATH</key><string>/usr/local/bin:/opt/homebrew/bin:/usr/bin:/bin:/usr/sbin:/sbin</string></dict>
  <key>RunAtLoad</key><true/><key>KeepAlive</key><true/>
  <key>StandardErrorPath</key><string>$dest/log.txt</string><key>StandardOutPath</key><string>$dest/log.txt</string>
</dict></plist>
PL
  launchctl unload "$plist" 2>/dev/null || true
  launchctl load "$plist"
else
  unit="$HOME/.config/systemd/user/mika-pc.service"
  mkdir -p "$(dirname "$unit")"
  cat > "$unit" <<UN
[Unit]
Description=Mika PC bridge (MCP over Tailscale)
After=network-online.target

[Service]
Environment=MIKA_PC_SHELL=$shell
ExecStart=$dest/venv/bin/python $dest/mika_pc.py
Restart=always
RestartSec=5

[Install]
WantedBy=default.target
UN
  systemctl --user daemon-reload
  systemctl --user enable --now mika-pc.service
  systemctl --user restart mika-pc.service
  # чтобы служба жила и без входа в систему (рабочий ПК после перезагрузки)
  loginctl enable-linger "$USER" 2>/dev/null || true
  # клавиатура и мышь — через /dev/uinput: нужен доступ группе input (один раз, с sudo)
  if [ ! -w /dev/uinput ]; then
    echo
    echo "Для клавиатуры и мыши выполните один раз:"
    echo "  echo 'KERNEL==\"uinput\", GROUP=\"input\", MODE=\"0660\", OPTIONS+=\"static_node=uinput\"' | sudo tee /etc/udev/rules.d/60-mika-uinput.rules && sudo udevadm control --reload && sudo udevadm trigger --name-match=uinput && sudo usermod -aG input \"$USER\""
  fi
fi
sleep 2
ip="$( (tailscale ip -4 2>/dev/null || /Applications/Tailscale.app/Contents/MacOS/Tailscale ip -4 2>/dev/null) | head -1)"
echo "Mika PC bridge: http://${ip:-<tailscale-ip>}:8765/mcp"
echo "Token file: $HOME/.config/mika-pc/token (enter it in Mika → MCP servers → Bearer token)"
