"""Mika PC bridge: a small MCP server so Mika on the phone can drive this computer.

Runs on Linux (GNOME/KDE, X11 or Wayland) and macOS. Listens only on the Tailscale address by default,
and every request must carry `Authorization: Bearer <token>` (token in ~/.config/mika-pc/token, 0600).

Full control (owner's choice): screen, keyboard, mouse and a terminal. Set MIKA_PC_SHELL=0 to drop the terminal
on a machine where that is too much — anything Mika reads (a web page, a message) could try to talk it into
running commands.
"""

from __future__ import annotations

import hmac
import io
import os
import platform
import secrets
import shutil
import socket
import subprocess
import sys
import time
from pathlib import Path

import uvicorn
from mcp.server.fastmcp import FastMCP, Image
from mcp.server.transport_security import TransportSecuritySettings

import pc_commands
import pc_input

MAC = sys.platform == "darwin"
CONF = Path.home() / ".config" / "mika-pc"
TOKEN_FILE = CONF / "token"
NOTES = CONF / "inbox.txt"
SHELL_ON = os.environ.get("MIKA_PC_SHELL", "1") == "1"
HOST_NAME = socket.gethostname()

mcp = FastMCP(
    f"pc-{HOST_NAME}",
    instructions=(
        f"Controls the computer '{HOST_NAME}' ({'macOS' if MAC else 'Linux'}). "
        "Use pc_status first if unsure the computer is on. Prefer run_shell and open_target/launch_app; drive the GUI with look_at_screen → mouse_click/type_text/key_press only when needed, and look again after acting. Answer the owner briefly."
    ),
    stateless_http=True,
    json_response=True,
    # the bearer token guards the endpoint; the Host header is a Tailscale IP or MagicDNS name, not a fixed list
    transport_security=TransportSecuritySettings(enable_dns_rebinding_protection=False),
)


def run(cmd: list[str], timeout: float = 15, input_text: str | None = None) -> str:
    """Runs argv without a shell; returns stdout (or the error) trimmed."""
    try:
        p = subprocess.run(
            cmd,
            capture_output=True,
            text=True,
            timeout=timeout,
            input=input_text,
            check=False,
        )
    except FileNotFoundError:
        return f"not installed: {cmd[0]}"
    except subprocess.TimeoutExpired:
        return f"timed out after {timeout:.0f}s"
    out = (p.stdout or "").strip()
    if p.returncode != 0:
        return f"exit {p.returncode}: {(p.stderr or out).strip()[:500]}"
    return out


def have(tool: str) -> bool:
    return shutil.which(tool) is not None


def gui_env() -> dict[str, str]:
    """A systemd user service may start before the desktop: borrow the session's display variables."""
    env = dict(os.environ)
    if MAC:
        return env
    uid = os.getuid()
    env.setdefault("XDG_RUNTIME_DIR", f"/run/user/{uid}")
    env.setdefault("DBUS_SESSION_BUS_ADDRESS", f"unix:path=/run/user/{uid}/bus")
    if (
        "WAYLAND_DISPLAY" not in env
        and Path(env["XDG_RUNTIME_DIR"], "wayland-0").exists()
    ):
        env["WAYLAND_DISPLAY"] = "wayland-0"
    env.setdefault("DISPLAY", ":0")
    return env


def gui(cmd: list[str], timeout: float = 15) -> str:
    try:
        p = subprocess.run(
            cmd,
            capture_output=True,
            text=True,
            timeout=timeout,
            env=gui_env(),
            check=False,
        )
    except FileNotFoundError:
        return f"not installed: {cmd[0]}"
    except subprocess.TimeoutExpired:
        return f"timed out after {timeout:.0f}s"
    return (
        (p.stdout or "").strip()
        if p.returncode == 0
        else f"exit {p.returncode}: {(p.stderr or '').strip()[:500]}"
    )


def spawn(cmd: list[str]) -> None:
    subprocess.Popen(
        cmd,
        env=gui_env(),
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
        start_new_session=True,
    )


# ---------------------------------------------------------------- tools


@mcp.tool()
def pc_status() -> dict:
    """Hostname, OS, uptime, CPU load, memory, disk, battery and GPUs of this computer."""
    info: dict = {"host": HOST_NAME, "os": f"{platform.system()} {platform.release()}"}
    try:
        info["load"] = [round(x, 2) for x in os.getloadavg()]
        info["cpus"] = os.cpu_count()
    except OSError:
        pass
    du = shutil.disk_usage(Path.home())
    info["disk_free_gb"] = round(du.free / 1e9, 1)
    if MAC:
        info["uptime"] = run(["uptime"])
        info["battery"] = run(["pmset", "-g", "batt"]).splitlines()[-1:] or None
        info["memory"] = run(["memory_pressure", "-Q"]).splitlines()[-1:] or None
    else:
        up = float(Path("/proc/uptime").read_text().split()[0])
        info["uptime_h"] = round(up / 3600, 1)
        mem = dict(
            line.split(":", 1)
            for line in Path("/proc/meminfo").read_text().splitlines()
            if ":" in line
        )
        total = int(mem["MemTotal"].split()[0]) / 1e6
        avail = int(mem["MemAvailable"].split()[0]) / 1e6
        info["memory_gb"] = {"total": round(total, 1), "available": round(avail, 1)}
        bat = next(iter(Path("/sys/class/power_supply").glob("BAT*")), None)
        if bat:
            info["battery"] = {
                "percent": int((bat / "capacity").read_text()),
                "status": (bat / "status").read_text().strip(),
            }
    gpus = gpu_status()
    if gpus:
        info["gpus"] = gpus
    return info


def gpu_status() -> list[dict] | None:
    if not have("nvidia-smi"):
        return None
    out = run(
        [
            "nvidia-smi",
            "--query-gpu=name,utilization.gpu,memory.used,memory.total,temperature.gpu,power.draw",
            "--format=csv,noheader,nounits",
        ]
    )
    rows = []
    for line in out.splitlines():
        f = [x.strip() for x in line.split(",")]
        if len(f) == 6:
            rows.append(
                {
                    "name": f[0],
                    "util_pct": f[1],
                    "mem_used_mb": f[2],
                    "mem_total_mb": f[3],
                    "temp_c": f[4],
                    "power_w": f[5],
                }
            )
    return rows or [{"error": out}]


@mcp.tool()
def gpu_processes() -> str:
    """What is running on the NVIDIA GPU right now (process, memory). Empty when nothing is."""
    if not have("nvidia-smi"):
        return "no NVIDIA GPU on this computer"
    return (
        run(
            [
                "nvidia-smi",
                "--query-compute-apps=pid,process_name,used_memory",
                "--format=csv,noheader",
            ]
        )
        or "nothing running on the GPU"
    )


@mcp.tool()
def open_target(target: str) -> str:
    """Open a URL (https://…), a file or a folder on the computer's screen with its default app."""
    if target.startswith("~"):
        target = str(Path(target).expanduser())
    spawn(["open", target] if MAC else ["xdg-open", target])
    return f"opened {target}"


@mcp.tool()
def launch_app(name: str) -> str:
    """Start a desktop app by name, e.g. 'firefox', 'telegram', 'code', 'spotify', 'terminal'."""
    if MAC:
        return gui(["open", "-a", name]) or f"launched {name}"
    wanted = name.lower().replace(" ", "")
    dirs = [
        Path("/usr/share/applications"),
        Path.home() / ".local/share/applications",
        Path("/var/lib/snapd/desktop/applications"),
        Path("/var/lib/flatpak/exports/share/applications"),
    ]
    best = None
    for d in dirs:
        for f in d.glob("*.desktop") if d.exists() else []:
            text = f.read_text(errors="ignore")
            label = next(
                (l[5:].strip() for l in text.splitlines() if l.startswith("Name=")),
                f.stem,
            )
            if wanted in f.stem.lower().replace("-", "").replace(
                ".", ""
            ) or wanted in label.lower().replace(" ", ""):
                best = f
                break
        if best:
            break
    if best:
        spawn(
            ["gtk-launch", best.stem]
            if have("gtk-launch")
            else ["gio", "launch", str(best)]
        )
        return f"launched {best.stem}"
    if have(name):
        spawn([name])
        return f"launched {name}"
    return f"no app called {name}"


@mcp.tool()
def notify(text: str, title: str = "Mika") -> str:
    """Show a notification on the computer's screen."""
    if MAC:
        script = (
            f"display notification {applescript(text)} with title {applescript(title)}"
        )
        return gui(["osascript", "-e", script]) or "shown"
    return gui(["notify-send", "-a", "Mika", title, text]) or "shown"


def applescript(s: str) -> str:
    return '"' + s.replace("\\", "\\\\").replace('"', '\\"') + '"'


@mcp.tool()
def media(action: str) -> str:
    """Control music/video playing on the computer: play, pause, toggle, next, previous, status."""
    a = action.lower()
    if MAC:
        cmd = {
            "play": "play",
            "pause": "pause",
            "toggle": "playpause",
            "next": "next track",
            "previous": "previous track",
        }.get(a)
        if not cmd:
            return "unknown action"
        return gui(["osascript", "-e", f'tell application "Music" to {cmd}']) or "ok"
    if not have("playerctl"):
        return "playerctl is not installed (sudo apt install playerctl)"
    if a == "status":
        return (
            gui(
                [
                    "playerctl",
                    "metadata",
                    "--format",
                    "{{status}}: {{artist}} — {{title}}",
                ]
            )
            or "nothing playing"
        )
    cmd = {
        "play": "play",
        "pause": "pause",
        "toggle": "play-pause",
        "next": "next",
        "previous": "previous",
    }.get(a)
    return (gui(["playerctl", cmd]) or "ok") if cmd else "unknown action"


@mcp.tool()
def volume(level: int | None = None, change: str | None = None) -> str:
    """Set output volume: level 0-100, or change='up'|'down'|'mute'|'unmute'."""
    if MAC:
        if change == "mute":
            return gui(["osascript", "-e", "set volume output muted true"]) or "muted"
        if change == "unmute":
            return (
                gui(["osascript", "-e", "set volume output muted false"]) or "unmuted"
            )
        cur = gui(["osascript", "-e", "output volume of (get volume settings)"])
        v = (
            level
            if level is not None
            else int(cur or 50) + (10 if change == "up" else -10)
        )
        v = max(0, min(100, v))
        return (
            gui(["osascript", "-e", f"set volume output volume {v}"]) or f"volume {v}"
        )
    sink = "@DEFAULT_AUDIO_SINK@"
    if change == "mute":
        return gui(["wpctl", "set-mute", sink, "1"]) or "muted"
    if change == "unmute":
        return gui(["wpctl", "set-mute", sink, "0"]) or "unmuted"
    if level is not None:
        return (
            gui(["wpctl", "set-volume", sink, f"{max(0, min(100, level)) / 100:.2f}"])
            or f"volume {level}"
        )
    if change in ("up", "down"):
        return (
            gui(
                [
                    "wpctl",
                    "set-volume",
                    "-l",
                    "1.0",
                    sink,
                    "10%+" if change == "up" else "10%-",
                ]
            )
            or change
        )
    return gui(["wpctl", "get-volume", sink])


@mcp.tool()
def lock_screen() -> str:
    """Lock the computer's screen."""
    if MAC:
        return gui(["pmset", "displaysleepnow"]) or "locked"
    out = gui(["loginctl", "lock-session"])
    return out or "locked"


@mcp.tool()
def suspend() -> str:
    """Put the computer to sleep (it wakes on keyboard/mouse). Only when the owner asks for it."""
    spawn(["pmset", "sleepnow"] if MAC else ["systemctl", "suspend"])
    return "going to sleep"


@mcp.tool()
def clipboard(text: str | None = None) -> str:
    """Without text: read the computer's clipboard. With text: put it on the clipboard (to paste on the computer)."""
    if MAC:
        if text is None:
            return run(["pbpaste"])[:4000]
        run(["pbcopy"], input_text=text)
        return "copied"
    wayland = "WAYLAND_DISPLAY" in gui_env() and have("wl-copy")
    if text is None:
        cmd = (
            ["wl-paste", "--no-newline"]
            if wayland
            else ["xclip", "-selection", "clipboard", "-o"]
        )
        return gui(cmd)[:4000]
    cmd = ["wl-copy"] if wayland else ["xclip", "-selection", "clipboard"]
    try:
        subprocess.run(cmd, input=text, text=True, env=gui_env(), timeout=5, check=True)
    except (subprocess.SubprocessError, FileNotFoundError) as e:
        return f"failed: {e}"
    return "copied"


SHOT_W = 1568  # wide enough to read text, small enough for the model


def grab(path: Path) -> str:
    if MAC:
        return gui(["screencapture", "-x", str(path)])
    if have("gnome-screenshot"):
        return gui(["gnome-screenshot", "-f", str(path)])
    if have("spectacle"):
        return gui(["spectacle", "-b", "-n", "-o", str(path)])
    if have("grim"):
        return gui(["grim", str(path)])
    return "no screenshot tool (install gnome-screenshot)"


_shot = {"w": 0, "h": 0}


@mcp.tool()
def look_at_screen() -> list:
    """See the computer's whole screen now (all monitors). Click/drag coordinates are pixels of THIS image."""
    from PIL import Image as PILImage

    CONF.mkdir(parents=True, exist_ok=True)
    path = CONF / "screen.png"
    path.unlink(missing_ok=True)
    res = grab(path)
    if not path.exists():
        return [f"screenshot failed: {res}"]
    img = PILImage.open(path).convert("RGB")
    if img.width > SHOT_W:
        img = img.resize((SHOT_W, round(img.height * SHOT_W / img.width)))
    _shot.update(w=img.width, h=img.height)
    buf = io.BytesIO()
    img.save(buf, "JPEG", quality=70)
    path.unlink(missing_ok=True)
    return [
        f"screen {img.width}x{img.height}",
        Image(data=buf.getvalue(), format="jpeg"),
    ]


def frac(x: float, y: float) -> tuple[float, float]:
    if not _shot["w"]:
        raise ValueError(
            "call look_at_screen first: coordinates are pixels of the last screenshot"
        )
    return x / _shot["w"], y / _shot["h"]


@mcp.tool()
def mouse_click(x: float, y: float, button: str = "left", count: int = 1) -> str:
    """Click at (x, y) in pixels of the last look_at_screen image. button: left|right|middle; count 2 = double-click."""
    d = pc_input.device()
    d.move(*frac(x, y))
    d.click(button, max(1, min(3, count)))
    return f"clicked {button} x{count} at {x:.0f},{y:.0f}"


@mcp.tool()
def mouse_move(x: float, y: float) -> str:
    """Move the pointer to (x, y) in pixels of the last look_at_screen image (e.g. to hover)."""
    pc_input.device().move(*frac(x, y))
    return "moved"


@mcp.tool()
def mouse_drag(x1: float, y1: float, x2: float, y2: float) -> str:
    """Drag with the left button from (x1, y1) to (x2, y2), pixels of the last look_at_screen image."""
    pc_input.device().drag(frac(x1, y1), frac(x2, y2))
    return "dragged"


@mcp.tool()
def scroll(down: int = 3, right: int = 0) -> str:
    """Scroll the mouse wheel where the pointer is: down>0 scrolls down, <0 up (lines); right likewise."""
    pc_input.device().scroll(down, right)
    return "scrolled"


@mcp.tool()
def key_press(keys: str) -> str:
    """Press a key or a combination, e.g. 'enter', 'ctrl+c', 'ctrl+shift+t', 'alt+tab', 'super', 'f5', 'ctrl+alt+t'."""
    pc_input.device().keys(keys)
    return f"pressed {keys}"


@mcp.tool()
def type_text(text: str, paste_keys: str = "", enter: bool = False) -> str:
    """Type text into the focused field (any language). It is pasted through the clipboard; paste_keys defaults to
    cmd+v on macOS and ctrl+v on Linux — in a Linux terminal use 'ctrl+shift+v'. enter=True presses Enter after."""
    saved = clipboard()
    clipboard(text)
    time.sleep(0.1)
    d = pc_input.device()
    d.keys(paste_keys or ("cmd+v" if MAC else "ctrl+v"))
    time.sleep(0.15)
    if enter:
        d.keys("enter")
    if saved and not saved.startswith(("exit ", "not installed")):
        time.sleep(0.3)
        clipboard(saved)
    return "typed"


@mcp.tool()
def note_to_pc(text: str) -> str:
    """Leave a note on the computer (appended to ~/.config/mika-pc/inbox.txt and shown as a notification)."""
    with NOTES.open("a") as f:
        f.write(time.strftime("%Y-%m-%d %H:%M ") + text.replace("\n", " ") + "\n")
    notify(text, "Mika: заметка")
    return "saved"


if SHELL_ON:

    @mcp.tool()
    def run_shell(command: str, timeout_sec: int = 60) -> str:
        """Run a shell command (bash) on the computer and return its output. Prefer this over clicking when it can be done in a terminal."""
        try:
            p = subprocess.run(
                ["bash", "-lc", command],
                capture_output=True,
                text=True,
                timeout=min(timeout_sec, 600),
                env=gui_env(),
                check=False,
            )
        except subprocess.TimeoutExpired:
            return "timed out"
        return (f"exit {p.returncode}\n" + (p.stdout + p.stderr)[-6000:]).strip()


@mcp.custom_route("/cmd", methods=["POST"])
async def instant_command(request):
    """Phone's fast path: {"text": "<phrase>"} → {"ok": true, "say": "..."} or {"ok": false} (then the model handles it)."""
    from starlette.concurrency import run_in_threadpool
    from starlette.responses import JSONResponse

    body = await request.json()
    cmd = pc_commands.parse(str(body.get("text", "")))
    if cmd is None:
        return JSONResponse({"ok": False})
    try:
        say = await run_in_threadpool(pc_commands.execute, cmd, sys.modules[__name__])
    except Exception as e:  # noqa: BLE001 — the phone just says it failed
        return JSONResponse({"ok": True, "say": f"Не получилось: {e}"})
    return JSONResponse({"ok": True, "say": say, "host": HOST_NAME})


# ---------------------------------------------------------------- auth + serve


def load_token() -> str:
    CONF.mkdir(parents=True, exist_ok=True, mode=0o700)
    if not TOKEN_FILE.exists():
        TOKEN_FILE.write_text(secrets.token_urlsafe(32))
        TOKEN_FILE.chmod(0o600)
    return TOKEN_FILE.read_text().strip()


class BearerAuth:
    def __init__(self, app, token: str):
        self.app = app
        self.expected = f"Bearer {token}".encode()

    async def __call__(self, scope, receive, send):
        if scope["type"] == "http":
            got = dict(scope.get("headers") or []).get(b"authorization", b"")
            if not hmac.compare_digest(got, self.expected):
                await send(
                    {
                        "type": "http.response.start",
                        "status": 401,
                        "headers": [(b"content-type", b"text/plain")],
                    }
                )
                await send({"type": "http.response.body", "body": b"unauthorized"})
                return
        await self.app(scope, receive, send)


def tailscale_ip() -> str | None:
    for cli in ("tailscale", "/Applications/Tailscale.app/Contents/MacOS/Tailscale"):
        if shutil.which(cli) or Path(cli).exists():
            ip = run([cli, "ip", "-4"]).splitlines()
            if ip and ip[0].startswith("100."):
                return ip[0]
    return None


def main() -> None:
    bind = os.environ.get("MIKA_PC_BIND") or tailscale_ip()
    if not bind:
        sys.exit("No Tailscale address; start Tailscale or set MIKA_PC_BIND")
    port = int(os.environ.get("MIKA_PC_PORT", "8765"))
    app = BearerAuth(mcp.streamable_http_app(), load_token())
    print(
        f"mika-pc on http://{bind}:{port}/mcp (shell {'ON' if SHELL_ON else 'off'})",
        flush=True,
    )
    uvicorn.run(app, host=bind, port=port, log_level="warning")


if __name__ == "__main__":
    main()
