"""Keyboard and mouse for the Mika PC bridge.

Linux: a virtual uinput device (works on Wayland and X11). The pointer is absolute (like a VM tablet), so a click
lands where the model saw it on the screenshot regardless of pointer acceleration; coordinates are fractions of
the whole desktop. Needs write access to /dev/uinput (udev rule in install.sh).
macOS: Quartz events (needs Accessibility permission for the Python binary).
"""

from __future__ import annotations

import subprocess
import sys
import time

MAC = sys.platform == "darwin"
ABS_MAX = 32767

# key names the model may use → evdev names
ALIASES = {
    "ctrl": "LEFTCTRL",
    "control": "LEFTCTRL",
    "alt": "LEFTALT",
    "shift": "LEFTSHIFT",
    "super": "LEFTMETA",
    "win": "LEFTMETA",
    "meta": "LEFTMETA",
    "cmd": "LEFTMETA",
    "command": "LEFTMETA",
    "enter": "ENTER",
    "return": "ENTER",
    "esc": "ESC",
    "escape": "ESC",
    "tab": "TAB",
    "space": "SPACE",
    "backspace": "BACKSPACE",
    "delete": "DELETE",
    "del": "DELETE",
    "up": "UP",
    "down": "DOWN",
    "left": "LEFT",
    "right": "RIGHT",
    "home": "HOME",
    "end": "END",
    "pageup": "PAGEUP",
    "pagedown": "PAGEDOWN",
    "printscreen": "SYSRQ",
    "volumeup": "VOLUMEUP",
    "volumedown": "VOLUMEDOWN",
    "mute": "MUTE",
    "playpause": "PLAYPAUSE",
}


class LinuxInput:
    def __init__(self) -> None:
        from evdev import AbsInfo, UInput
        from evdev import ecodes as e

        self.e = e
        keys = [v for k, v in e.ecodes.items() if k.startswith("KEY_") and v < 0x200]
        self.kbd = UInput({e.EV_KEY: keys}, name="mika-pc-keyboard")
        absinfo = AbsInfo(0, 0, ABS_MAX, 0, 0, 0)
        self.ptr = UInput(
            {
                e.EV_KEY: [e.BTN_LEFT, e.BTN_RIGHT, e.BTN_MIDDLE],
                e.EV_ABS: [(e.ABS_X, absinfo), (e.ABS_Y, absinfo)],
                e.EV_REL: [e.REL_WHEEL, e.REL_HWHEEL],
            },
            name="mika-pc-pointer",
        )
        time.sleep(0.3)  # let the compositor pick the new devices up

    def code(self, name: str) -> int:
        n = ALIASES.get(name.lower(), name.upper())
        c = self.e.ecodes.get(f"KEY_{n}")
        if c is None:
            raise ValueError(f"unknown key: {name}")
        return c

    def keys(self, combo: str) -> None:
        codes = [
            self.code(k.strip()) for k in combo.replace(" ", "").split("+") if k.strip()
        ]
        for c in codes:
            self.kbd.write(self.e.EV_KEY, c, 1)
            self.kbd.syn()
            time.sleep(0.01)
        for c in reversed(codes):
            self.kbd.write(self.e.EV_KEY, c, 0)
            self.kbd.syn()
            time.sleep(0.01)

    def move(self, fx: float, fy: float) -> None:
        self.ptr.write(
            self.e.EV_ABS, self.e.ABS_X, round(max(0.0, min(1.0, fx)) * ABS_MAX)
        )
        self.ptr.write(
            self.e.EV_ABS, self.e.ABS_Y, round(max(0.0, min(1.0, fy)) * ABS_MAX)
        )
        self.ptr.syn()
        time.sleep(0.05)

    def click(self, button: str = "left", count: int = 1) -> None:
        btn = {
            "left": self.e.BTN_LEFT,
            "right": self.e.BTN_RIGHT,
            "middle": self.e.BTN_MIDDLE,
        }[button]
        for _ in range(count):
            self.ptr.write(self.e.EV_KEY, btn, 1)
            self.ptr.syn()
            time.sleep(0.03)
            self.ptr.write(self.e.EV_KEY, btn, 0)
            self.ptr.syn()
            time.sleep(0.06)

    def drag(self, f0: tuple[float, float], f1: tuple[float, float]) -> None:
        self.move(*f0)
        self.ptr.write(self.e.EV_KEY, self.e.BTN_LEFT, 1)
        self.ptr.syn()
        for i in range(1, 11):
            self.move(
                f0[0] + (f1[0] - f0[0]) * i / 10, f0[1] + (f1[1] - f0[1]) * i / 10
            )
        self.ptr.write(self.e.EV_KEY, self.e.BTN_LEFT, 0)
        self.ptr.syn()

    def scroll(self, dy: int, dx: int = 0) -> None:
        if dy:
            self.ptr.write(self.e.EV_REL, self.e.REL_WHEEL, -dy)
        if dx:
            self.ptr.write(self.e.EV_REL, self.e.REL_HWHEEL, dx)
        self.ptr.syn()


class MacInput:
    """Quartz events; coordinates are fractions of the main display."""

    def __init__(self) -> None:
        import Quartz

        self.q = Quartz
        b = Quartz.CGDisplayBounds(Quartz.CGMainDisplayID())
        self.w, self.h = b.size.width, b.size.height
        self.pos = (self.w / 2, self.h / 2)

    def keys(self, combo: str) -> None:
        names = [k.strip().lower() for k in combo.split("+") if k.strip()]
        mods = {
            "cmd",
            "command",
            "meta",
            "super",
            "win",
            "ctrl",
            "control",
            "alt",
            "option",
            "shift",
        }
        main = [n for n in names if n not in mods]
        used = [n for n in names if n in mods]
        using = ", ".join(
            {
                "cmd": "command",
                "command": "command",
                "meta": "command",
                "super": "command",
                "win": "command",
                "ctrl": "control",
                "control": "control",
                "alt": "option",
                "option": "option",
                "shift": "shift",
            }[m]
            + " down"
            for m in used
        )
        special = {
            "enter": 36,
            "return": 36,
            "tab": 48,
            "space": 49,
            "backspace": 51,
            "esc": 53,
            "escape": 53,
            "left": 123,
            "right": 124,
            "down": 125,
            "up": 126,
            "delete": 117,
            "home": 115,
            "end": 119,
        }
        key = main[0] if main else ""
        what = f"key code {special[key]}" if key in special else f'keystroke "{key}"'
        script = f'tell application "System Events" to {what}' + (
            f" using {{{using}}}" if using else ""
        )
        subprocess.run(["osascript", "-e", script], check=False, timeout=10)

    def _mouse(self, kind: int, button: int = 0) -> None:
        ev = self.q.CGEventCreateMouseEvent(None, kind, self.pos, button)
        self.q.CGEventPost(self.q.kCGHIDEventTap, ev)

    def move(self, fx: float, fy: float) -> None:
        self.pos = (fx * self.w, fy * self.h)
        self._mouse(self.q.kCGEventMouseMoved)
        time.sleep(0.05)

    def click(self, button: str = "left", count: int = 1) -> None:
        q = self.q
        down, up, b = {
            "left": (
                q.kCGEventLeftMouseDown,
                q.kCGEventLeftMouseUp,
                q.kCGMouseButtonLeft,
            ),
            "right": (
                q.kCGEventRightMouseDown,
                q.kCGEventRightMouseUp,
                q.kCGMouseButtonRight,
            ),
            "middle": (
                q.kCGEventOtherMouseDown,
                q.kCGEventOtherMouseUp,
                q.kCGMouseButtonCenter,
            ),
        }[button]
        for i in range(count):
            for kind in (down, up):
                ev = q.CGEventCreateMouseEvent(None, kind, self.pos, b)
                q.CGEventSetIntegerValueField(ev, q.kCGMouseEventClickState, i + 1)
                q.CGEventPost(q.kCGHIDEventTap, ev)
            time.sleep(0.06)

    def drag(self, f0: tuple[float, float], f1: tuple[float, float]) -> None:
        q = self.q
        self.move(*f0)
        self._mouse(q.kCGEventLeftMouseDown)
        for i in range(1, 11):
            self.pos = (
                (f0[0] + (f1[0] - f0[0]) * i / 10) * self.w,
                (f0[1] + (f1[1] - f0[1]) * i / 10) * self.h,
            )
            self._mouse(q.kCGEventLeftMouseDragged)
            time.sleep(0.02)
        self._mouse(q.kCGEventLeftMouseUp)

    def scroll(self, dy: int, dx: int = 0) -> None:
        ev = self.q.CGEventCreateScrollWheelEvent(
            None, self.q.kCGScrollEventUnitLine, 2, -dy, dx
        )
        self.q.CGEventPost(self.q.kCGHIDEventTap, ev)


_dev: LinuxInput | MacInput | None = None


def device() -> LinuxInput | MacInput:
    global _dev
    if _dev is None:
        _dev = MacInput() if MAC else LinuxInput()
    return _dev
