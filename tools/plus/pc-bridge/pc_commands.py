"""Instant PC commands: a spoken phrase (RU/EN) → an action on this computer, no language model involved.

`parse(text)` is pure (tested without touching the machine); `execute(cmd)` runs it. Unknown phrases return None
so the phone hands them to the model with the full MCP tools instead.
"""

from __future__ import annotations

import re
import shutil
import subprocess
import sys
import threading
import time
from dataclasses import dataclass, field
from pathlib import Path
from urllib.parse import quote_plus

MAC = sys.platform == "darwin"


@dataclass
class Cmd:
    kind: str
    arg: str = ""
    extra: dict = field(default_factory=dict)


# ------------------------------------------------------------------ parsing


def norm(text: str) -> str:
    t = text.lower().replace("ё", "е")
    t = re.sub(r"^\s*(эй[,\s]+)?(мика|mika)[,\s!.]*", "", t)
    t = re.sub(
        r"^(на|в)\s+(компе|компьютере|ноуте|ноутбуке|маке|макбуке|рабочем|работе|пк|пэка|десктопе)\s*",
        "",
        t,
    )
    t = re.sub(r"[!?«»\"]", " ", t)
    t = re.sub(r"\b(пожалуйста|please|давай|можешь|мне)\b", " ", t)
    return re.sub(r"\s+", " ", t).strip(" ,.")


KEYS: list[tuple[str, str]] = [
    # (pattern, keys) — window/editor shortcuts; on macOS ctrl→cmd is applied at execution
    (r"скопируй|копировать|copy", "ctrl+c"),
    (r"вставь|вставить|paste", "ctrl+v"),
    (r"вырежи|вырезать|cut", "ctrl+x"),
    (r"отмени|отменить|undo|верни как было", "ctrl+z"),
    (r"повтори действие|redo|верни отмену", "ctrl+shift+z"),
    (r"сохрани|сохранить|save", "ctrl+s"),
    (r"выдели все|выделить все|select all", "ctrl+a"),
    (r"найди на странице|поиск на странице|find", "ctrl+f"),
    (r"новая вкладка|открой вкладку|new tab", "ctrl+t"),
    (r"закрой вкладку|close tab", "ctrl+w"),
    (r"верни вкладку|открой закрытую вкладку|reopen tab", "ctrl+shift+t"),
    (r"следующая вкладка|next tab", "ctrl+tab"),
    (r"предыдущая вкладка|previous tab", "ctrl+shift+tab"),
    (r"обнови( страницу)?|перезагрузи страницу|refresh|reload", "f5"),
    (r"новое окно|new window", "ctrl+n"),
    (r"полный экран|на весь экран|fullscreen", "f11"),
    (r"переключи окно|следующее окно|switch window|alt tab", "alt+tab"),
    (r"покажи рабочий стол|сверни все|show desktop", "super+d"),
    (r"сверни окно|minimize", "super+h"),
    (r"разверни окно|maximize", "super+up"),
    (r"закрой окно|close window", "alt+f4"),
    (r"окно влево|прикрепи влево", "super+left"),
    (r"окно вправо|прикрепи вправо", "super+right"),
    (r"увеличь масштаб|приблизь|zoom in", "ctrl+equal"),
    (r"уменьши масштаб|отдали|zoom out", "ctrl+minus"),
    (r"сбрось масштаб|обычный масштаб|reset zoom", "ctrl+0"),
    (r"нажми (энтер|enter|ввод)|enter", "enter"),
    (r"нажми (эскейп|escape|esc)|отмена|escape", "esc"),
    (r"нажми пробел|space", "space"),
    (r"назад в браузере|browser back", "alt+left"),
    (r"вперед в браузере|browser forward", "alt+right"),
    (r"печать|распечатай|print", "ctrl+p"),
    (r"открой обзор|все окна|activities|overview", "super"),
    (r"открой терминал|запусти терминал|terminal", "ctrl+alt+t"),
    (r"история браузера|browser history", "ctrl+h"),
    (r"загрузки браузера|browser downloads", "ctrl+j"),
    (r"закладка|добавь в закладки|bookmark", "ctrl+d"),
    (r"адресная строка|address bar", "ctrl+l"),
]

SITES = {
    "ютуб": "https://youtube.com",
    "youtube": "https://youtube.com",
    "гитхаб": "https://github.com",
    "github": "https://github.com",
    "почту": "https://mail.google.com",
    "почта": "https://mail.google.com",
    "gmail": "https://mail.google.com",
    "чатгпт": "https://chatgpt.com",
    "chatgpt": "https://chatgpt.com",
    "клод": "https://claude.ai",
    "claude": "https://claude.ai",
    "переводчик": "https://translate.google.com",
    "карты": "https://maps.google.com",
    "календарь": "https://calendar.google.com",
    "диск": "https://drive.google.com",
    "гугл диск": "https://drive.google.com",
    "хаггинг фейс": "https://huggingface.co",
    "huggingface": "https://huggingface.co",
    "вандб": "https://wandb.ai",
    "wandb": "https://wandb.ai",
    "васт": "https://cloud.vast.ai",
    "vast": "https://cloud.vast.ai",
    "телеграм веб": "https://web.telegram.org",
    "инстаграм": "https://instagram.com",
    "нетфликс": "https://netflix.com",
    "спотифай веб": "https://open.spotify.com",
    "кинопоиск": "https://kinopoisk.ru",
    "вк": "https://vk.com",
    "погоду": "https://www.google.com/search?q=погода",
    "погода": "https://www.google.com/search?q=погода",
    "новости": "https://news.google.com",
    "твиттер": "https://x.com",
    "реддит": "https://reddit.com",
}

FOLDERS = {
    "загрузки": "Downloads",
    "downloads": "Downloads",
    "документы": "Documents",
    "documents": "Documents",
    "картинки": "Pictures",
    "изображения": "Pictures",
    "фото": "Pictures",
    "pictures": "Pictures",
    "рабочий стол": "Desktop",
    "desktop": "Desktop",
    "видео": "Videos",
    "videos": "Videos",
    "музыку": "Music",
    "музыка": "Music",
    "music": "Music",
    "домашнюю папку": "",
    "домашняя папка": "",
    "home": "",
    "проекты": "src",
    "скриншоты": "Pictures/Screenshots",
}

APPS = {
    "браузер": "firefox",
    "фаерфокс": "firefox",
    "firefox": "firefox",
    "хром": "google-chrome",
    "chrome": "google-chrome",
    "телеграм": "telegram",
    "телегу": "telegram",
    "telegram": "telegram",
    "вскод": "code",
    "vs code": "code",
    "код": "code",
    "редактор кода": "code",
    "спотифай": "spotify",
    "spotify": "spotify",
    "файлы": "nautilus",
    "проводник": "nautilus",
    "настройки": "gnome-control-center",
    "калькулятор": "gnome-calculator",
    "стим": "steam",
    "steam": "steam",
    "дискорд": "discord",
    "discord": "discord",
    "обс": "obs",
    "obs": "obs",
    "блендер": "blender",
    "blender": "blender",
    "слак": "slack",
    "зум": "zoom",
    "заметки": "gnome-text-editor",
    "текстовый редактор": "gnome-text-editor",
    "системный монитор": "gnome-system-monitor",
    "диспетчер задач": "gnome-system-monitor",
    "vlc": "vlc",
    "влс": "vlc",
    "гимп": "gimp",
    "почтовый клиент": "thunderbird",
    "тандерберд": "thunderbird",
    "libreoffice": "libreoffice",
    "ворд": "libreoffice --writer",
    "эксель": "libreoffice --calc",
    "obsidian": "obsidian",
    "обсидиан": "obsidian",
}


def parse(text: str) -> Cmd | None:
    t = norm(text)
    if not t:
        return None

    def m(p: str) -> re.Match | None:
        return re.fullmatch(p, t)

    # --- медиа и звук
    if m(r"(пауза|поставь на паузу|останови музыку|стоп музыка|pause)"):
        return Cmd("media", "pause")
    if m(r"(играй|продолжи|включи музыку|play|resume|плей)"):
        return Cmd("media", "play")
    if m(r"(следующ\w*( трек| песн\w*)?|дальше|next|переключи трек)"):
        return Cmd("media", "next")
    if m(r"(предыдущ\w*( трек| песн\w*)?|прошл\w* трек|previous)"):
        return Cmd("media", "previous")
    if m(r"(что играет|что за песня|какая песня играет|what'?s playing)"):
        return Cmd("media", "status")
    if m(r"(громче|прибавь звук|сделай громче|volume up|louder)"):
        return Cmd("volume", "up")
    if m(r"(тише|убавь звук|сделай тише|volume down|quieter)"):
        return Cmd("volume", "down")
    if m(r"(выключи звук|без звука|mute|заглуши)"):
        return Cmd("volume", "mute")
    if m(r"(включи звук|верни звук|unmute)"):
        return Cmd("volume", "unmute")
    if r := m(r"(громкость|звук|volume)( на| to)? (\d{1,3})( процент\w*|%)?"):
        return Cmd("volume", "set", {"level": min(100, int(r.group(3)))})
    if m(r"(громкость|звук)( на)? (максимум|полную)"):
        return Cmd("volume", "set", {"level": 100})

    # --- питание и экран
    if m(r"(заблокируй( экран| комп\w*| ноут\w*)?|lock( screen)?|блокировка)"):
        return Cmd("power", "lock")
    if m(r"(усыпи|спящий режим|в сон|уложи спать|suspend|sleep)( комп\w*| ноут\w*)?"):
        return Cmd("power", "suspend")
    if m(r"(выключи|выруби) (комп\w*|ноут\w*|пк|мак)|shutdown|выключение"):
        return Cmd("power", "shutdown")
    if m(r"(перезагрузи|перезапусти) (комп\w*|ноут\w*|пк|мак)|reboot|restart computer"):
        return Cmd("power", "reboot")
    if m(r"(отмени|отмена) (выключени\w*|перезагрузк\w*)|cancel shutdown"):
        return Cmd("power", "cancel")
    if m(r"(погаси|выключи) (экран|монитор)|screen off"):
        return Cmd("power", "screen_off")
    if m(r"(ярче|прибавь яркость|brighter)"):
        return Cmd("brightness", "up")
    if m(r"(темнее|убавь яркость|dimmer)"):
        return Cmd("brightness", "down")
    if r := m(r"яркость( на)? (\d{1,3})( процент\w*|%)?"):
        return Cmd("brightness", "set", {"level": min(100, int(r.group(2)))})

    # --- внешний вид и режимы
    if m(r"(темн\w* тем\w*|включи темную тему|dark mode)"):
        return Cmd("theme", "dark")
    if m(r"(светл\w* тем\w*|включи светлую тему|light mode)"):
        return Cmd("theme", "light")
    if m(r"(включи )?ночн\w* (свет|режим)|night light( on)?"):
        return Cmd("nightlight", "on")
    if m(r"выключи ночн\w* (свет|режим)|night light off"):
        return Cmd("nightlight", "off")
    if m(r"(включи )?не беспокоить|do not disturb( on)?"):
        return Cmd("dnd", "on")
    if m(r"выключи не беспокоить|do not disturb off"):
        return Cmd("dnd", "off")
    if m(r"(включи )?(блютуз|bluetooth)( on)?"):
        return Cmd("bluetooth", "on")
    if m(r"(выключи|отключи) (блютуз|bluetooth)|bluetooth off"):
        return Cmd("bluetooth", "off")

    # --- состояние
    if m(r"(как (там )?(комп|ноут|пк|дела)\w*|статус|status|состояние( компа)?)"):
        return Cmd("info", "summary")
    if m(r"(сколько )?(заряд\w*|батаре\w*|battery)( осталось)?"):
        return Cmd("info", "battery")
    if m(r"(загрузка|нагрузка) (процессора|цпу|cpu)|cpu|процессор"):
        return Cmd("info", "cpu")
    if m(r"(сколько )?(памят\w*|оперативк\w*|ram|озу)( свободно| занято)?"):
        return Cmd("info", "memory")
    if m(r"(сколько )?(места|диск\w*)( свободно| осталось)?( на диске)?|disk space"):
        return Cmd("info", "disk")
    if m(r"(как )?(видеокарт\w*|гпу|gpu|видюх\w*)( загружена| статус)?|nvidia"):
        return Cmd("info", "gpu")
    if m(
        r"(что )?(обучается|тренируется|крутится на (видеокарте|гпу|видюхе))|что на (видеокарте|гпу|видюхе)"
    ):
        return Cmd("info", "gpu_procs")
    if m(r"(какая )?температур\w*( процессора| видеокарты)?|temperature"):
        return Cmd("info", "temp")
    if m(r"(сколько )?(аптайм|работает без перезагрузки|uptime)"):
        return Cmd("info", "uptime")
    if m(r"(какой )?(ip|айпи)( адрес)?|ip address"):
        return Cmd("info", "ip")
    if m(r"(какой )?(вайфай|wi-?fi|wifi)|к какой сети подключен"):
        return Cmd("info", "wifi")
    if m(
        r"(что )?(жрет|ест|грузит) (процессор|память|комп)|топ процессов|top processes"
    ):
        return Cmd("info", "top")
    if m(r"(какие )?(контейнеры|докер|docker)( работают)?|docker ps"):
        return Cmd("info", "docker")
    if m(r"(какая )?версия (системы|убунту|ос|macos)|os version"):
        return Cmd("info", "os")
    if m(r"(кто )?(залогинен|в системе)|who"):
        return Cmd("info", "who")

    # --- буфер обмена и текст
    if m(r"(что в буфере( обмена)?|прочитай буфер( обмена)?|clipboard)"):
        return Cmd("clipboard", "read")
    if m(r"(очисти|почисти) буфер( обмена)?"):
        return Cmd("clipboard", "clear")
    if r := re.fullmatch(r"(скопируй в буфер|в буфер|copy text)[,:]?\s+(.+)", t):
        return Cmd("clipboard", "set", {"text": original_tail(text, r.group(2))})
    if r := re.fullmatch(
        r"(напечатай|напиши текст|набери текст|введи|type)[,:]?\s+(.+)", t
    ):
        return Cmd("type", original_tail(text, r.group(2)))
    if r := re.fullmatch(
        r"(покажи на экране|выведи на экран|напиши на экране|уведомление)[,:]?\s+(.+)",
        t,
    ):
        return Cmd("notify", original_tail(text, r.group(2)))

    # --- таймер на компе
    if r := m(r"(таймер|timer)( на)? (\d+) (минут\w*|мин|секунд\w*|сек|час\w*)"):
        n = int(r.group(3))
        unit = r.group(4)
        sec = n * (
            3600 if unit.startswith("час") else 60 if unit.startswith("мин") else 1
        )
        return Cmd("timer", str(sec))

    # --- скриншот, корзина, папки
    if m(r"(сделай )?(скриншот|скрин|снимок экрана|screenshot)"):
        return Cmd("screenshot")
    if m(r"(очисти|почисти|опустоши) корзин\w*|empty trash"):
        return Cmd("trash", "empty")
    if m(
        r"(открой )?(последн\w* (загрузк\w*|скачанн\w*( файл)?)|что я скачал последним)"
    ):
        return Cmd("folder", "latest_download")
    for word, sub in FOLDERS.items():
        if m(rf"(открой |покажи )?(папку )?{re.escape(word)}"):
            return Cmd("folder", sub)

    # --- поиск и сайты
    if r := m(
        r"(загугли|погугли|найди в интернете|найди в гугле|поищи|google|search)\s+(.+)"
    ):
        return Cmd("url", "https://www.google.com/search?q=" + quote_plus(r.group(2)))
    if r := m(r"(найди|поищи|включи|открой) (на|в) (ютубе|youtube)\s+(.+)"):
        return Cmd(
            "url",
            "https://www.youtube.com/results?search_query=" + quote_plus(r.group(4)),
        )
    if r := m(r"(переведи)\s+(.+?)(\s+на (английский|русский|туркменский|малайский))?"):
        lang = {
            "английский": "en",
            "русский": "ru",
            "туркменский": "tk",
            "малайский": "ms",
        }.get(r.group(4) or "английский", "en")
        return Cmd(
            "url",
            f"https://translate.google.com/?sl=auto&tl={lang}&text="
            + quote_plus(r.group(2)),
        )
    if r := m(r"(найди на карте|покажи на карте|где находится)\s+(.+)"):
        return Cmd(
            "url", "https://www.google.com/maps/search/" + quote_plus(r.group(2))
        )
    if r := m(
        r"(открой|зайди на|перейди на) (сайт )?([a-z0-9-]+(?:[. ](?:точка )?[a-z0-9-]+)*[. ](?:com|ru|org|net|io|ai|dev|tm|me|tv|app|co|my))"
    ):
        host = re.sub(r"\s*(точка\s*)?\s", ".", r.group(3)).replace("..", ".")
        return Cmd("url", "https://" + host)
    for word, url in SITES.items():
        if m(rf"(открой |зайди на |зайди в |покажи )?{re.escape(word)}"):
            return Cmd("url", url)

    # --- окна и клавиши
    for pattern, keys in KEYS:
        if m(rf"({pattern})"):
            return Cmd("keys", keys)
    if r := m(r"(нажми|press)\s+([a-z0-9+ ]+)"):
        return Cmd("keys", r.group(2).replace(" плюс ", "+").replace(" ", ""))
    if r := m(r"(прокрути|листай|scroll) (вниз|down)( сильно| много)?"):
        return Cmd("scroll", "10" if r.group(3) else "5")
    if r := m(r"(прокрути|листай|scroll) (вверх|up)( сильно| много)?"):
        return Cmd("scroll", "-10" if r.group(3) else "-5")

    # --- приложения
    if (r := m(r"(закрой|выключи|убей|kill|close) (приложение )?(.+)")) and r.group(
        3
    ) in APPS:
        return Cmd("close", APPS[r.group(3)].split()[0])
    if (
        r := m(r"(открой|запусти|включи|open|launch|start) (приложение )?(.+)")
    ) and r.group(3) in APPS:
        return Cmd("launch", APPS[r.group(3)])
    return None


def original_tail(raw: str, lowered_tail: str) -> str:
    """The text the owner dictated with its original case (the parse works on a lowercased copy)."""
    i = raw.lower().replace("ё", "е").rfind(lowered_tail)
    return raw[i : i + len(lowered_tail)] if i >= 0 else lowered_tail


# ------------------------------------------------------------------ execution


def _run(
    cmd: list[str], timeout: float = 10, env: dict | None = None
) -> tuple[int, str]:
    try:
        p = subprocess.run(
            cmd, capture_output=True, text=True, timeout=timeout, env=env, check=False
        )
    except FileNotFoundError:
        return 127, f"нет программы {cmd[0]}"
    except subprocess.TimeoutExpired:
        return 124, "не дождался ответа"
    return p.returncode, (p.stdout or p.stderr).strip()


def execute(c: Cmd, tools) -> str:
    """Runs [c]; [tools] is the bridge module (reuses its GUI helpers). Returns a short Russian answer."""
    env = tools.gui_env()
    if c.kind == "media":
        out = tools.media(c.arg)
        return out if c.arg == "status" else "Готово."
    if c.kind == "volume":
        if c.arg == "set":
            tools.volume(level=c.extra["level"])
            return f"Громкость {c.extra['level']}."
        tools.volume(change=c.arg)
        return {"mute": "Звук выключен.", "unmute": "Звук включён."}.get(
            c.arg, "Готово."
        )
    if c.kind == "power":
        return power(c.arg, tools)
    if c.kind == "brightness":
        return brightness(c, env)
    if c.kind == "theme":
        if MAC:
            dark = "true" if c.arg == "dark" else "false"
            _run(
                [
                    "osascript",
                    "-e",
                    f'tell app "System Events" to tell appearance preferences to set dark mode to {dark}',
                ]
            )
        else:
            scheme = "prefer-dark" if c.arg == "dark" else "default"
            _run(
                [
                    "gsettings",
                    "set",
                    "org.gnome.desktop.interface",
                    "color-scheme",
                    scheme,
                ],
                env=env,
            )
        return "Тёмная тема." if c.arg == "dark" else "Светлая тема."
    if c.kind == "nightlight":
        _run(
            [
                "gsettings",
                "set",
                "org.gnome.settings-daemon.plugins.color",
                "night-light-enabled",
                "true" if c.arg == "on" else "false",
            ],
            env=env,
        )
        return "Ночной свет включён." if c.arg == "on" else "Ночной свет выключен."
    if c.kind == "dnd":
        _run(
            [
                "gsettings",
                "set",
                "org.gnome.desktop.notifications",
                "show-banners",
                "false" if c.arg == "on" else "true",
            ],
            env=env,
        )
        return (
            "Не беспокоить включено." if c.arg == "on" else "Не беспокоить выключено."
        )
    if c.kind == "bluetooth":
        code, out = _run(
            ["rfkill", "unblock" if c.arg == "on" else "block", "bluetooth"]
        )
        return (
            ("Bluetooth включён." if c.arg == "on" else "Bluetooth выключен.")
            if code == 0
            else f"Не вышло: {out}"
        )
    if c.kind == "info":
        return info(c.arg, tools)
    if c.kind == "clipboard":
        if c.arg == "read":
            text = tools.clipboard()
            return f"В буфере: {text[:500]}" if text else "Буфер пуст."
        tools.clipboard("" if c.arg == "clear" else c.extra["text"])
        return "Буфер очищен." if c.arg == "clear" else "Скопировал."
    if c.kind == "type":
        tools.type_text(c.arg)
        return "Напечатал."
    if c.kind == "notify":
        tools.notify(c.arg)
        return "Показал."
    if c.kind == "timer":
        sec = int(c.arg)
        threading.Timer(
            sec, lambda: tools.notify(f"Таймер {fmt_dur(sec)} истёк", "Mika: таймер")
        ).start()
        return f"Таймер на компе: {fmt_dur(sec)}."
    if c.kind == "screenshot":
        out_dir = Path.home() / "Pictures" / "Screenshots"
        out_dir.mkdir(parents=True, exist_ok=True)
        path = out_dir / time.strftime("Mika-%Y%m%d-%H%M%S.png")
        tools.grab(path)
        return f"Скриншот: {path.name}" if path.exists() else "Скриншот не получился."
    if c.kind == "trash":
        code, out = _run(
            ["osascript", "-e", 'tell app "Finder" to empty trash']
            if MAC
            else ["gio", "trash", "--empty"],
            env=env,
        )
        return "Корзина пуста." if code == 0 else f"Не вышло: {out}"
    if c.kind == "folder":
        if c.arg == "latest_download":
            files = sorted(
                (Path.home() / "Downloads").glob("*"),
                key=lambda p: p.stat().st_mtime,
                reverse=True,
            )
            if not files:
                return "В загрузках пусто."
            tools.open_target(str(files[0]))
            return f"Открыл {files[0].name}."
        path = Path.home() / c.arg
        tools.open_target(str(path))
        return f"Открыл {path.name or 'домашнюю папку'}."
    if c.kind == "url":
        tools.open_target(c.arg)
        return "Открыл."
    if c.kind == "keys":
        keys = (
            c.arg.replace("ctrl+", "cmd+")
            if MAC and c.arg.startswith("ctrl+") and "alt" not in c.arg
            else c.arg
        )
        tools.key_press(keys)
        return "Ок."
    if c.kind == "scroll":
        tools.scroll(int(c.arg))
        return "Ок."
    if c.kind == "launch":
        return (
            "Запускаю."
            if not tools.launch_app(c.arg).startswith("no app")
            else "Не нашёл такое приложение."
        )
    if c.kind == "close":
        code, _ = _run(["pkill", "-f", c.arg])
        return "Закрыл." if code == 0 else "Оно не запущено."
    return "Не понял команду."


def power(arg: str, tools) -> str:
    if arg == "lock":
        tools.lock_screen()
        return "Заблокировал."
    if arg == "suspend":
        tools.suspend()
        return "Усыпляю."
    if arg == "screen_off":
        if MAC:
            _run(["pmset", "displaysleepnow"])
        else:
            _run(
                [
                    "busctl",
                    "--user",
                    "call",
                    "org.gnome.Shell",
                    "/org/gnome/ScreenSaver",
                    "org.gnome.ScreenSaver",
                    "SetActive",
                    "b",
                    "true",
                ],
                env=tools.gui_env(),
            )
        return "Экран выключен."
    if arg in ("shutdown", "reboot"):
        # через минуту: успеешь передумать («отмени выключение»)
        cmd = (
            [
                "osascript",
                "-e",
                f'delay 60\ntell app "System Events" to {"shut down" if arg == "shutdown" else "restart"}',
            ]
            if MAC
            else ["shutdown", "-r" if arg == "reboot" else "-h", "+1"]
        )
        subprocess.Popen(
            cmd,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            start_new_session=True,
        )
        return (
            "Выключу" if arg == "shutdown" else "Перезагружу"
        ) + " через минуту. Скажи «отмени выключение», если передумал."
    if arg == "cancel":
        if MAC:
            _run(["pkill", "-f", "delay 60"])
        else:
            _run(["shutdown", "-c"])
        return "Отменил."
    return "Не понял."


def brightness(c: Cmd, env: dict) -> str:
    if shutil.which("brightnessctl"):
        val = {"up": "+10%", "down": "10%-"}.get(c.arg, f"{c.extra.get('level', 50)}%")
        code, out = _run(["brightnessctl", "set", val])
        return "Готово." if code == 0 else f"Не вышло: {out}"
    method = {"up": "StepUp", "down": "StepDown"}.get(c.arg)
    if method:
        code, out = _run(
            [
                "gdbus",
                "call",
                "--session",
                "--dest",
                "org.gnome.SettingsDaemon.Power",
                "--object-path",
                "/org/gnome/SettingsDaemon/Power",
                "--method",
                f"org.gnome.SettingsDaemon.Power.Screen.{method}",
            ],
            env=env,
        )
        return "Готово." if code == 0 else f"Не вышло: {out}"
    return "Точную яркость здесь не выставить, скажи «ярче» или «темнее»."


def info(arg: str, tools) -> str:
    st = tools.pc_status()
    if arg == "battery":
        b = st.get("battery")
        if not b:
            return "Батареи нет, это настольный компьютер."
        if isinstance(b, dict):
            return f"Заряд {b['percent']}%, {'заряжается' if b['status'] == 'Charging' else 'от батареи' if b['status'] == 'Discharging' else b['status']}."
        return f"Батарея: {b}"
    if arg == "cpu":
        load = st.get("load", [0])[0]
        return f"Загрузка процессора {round(100 * load / max(1, st.get('cpus', 1)))}% ({st.get('cpus')} ядер)."
    if arg == "memory":
        mem = st.get("memory_gb") or st.get("memory")
        return (
            f"Память: свободно {mem['available']} из {mem['total']} ГБ."
            if isinstance(mem, dict)
            else f"Память: {mem}"
        )
    if arg == "disk":
        return f"Свободно на диске {st['disk_free_gb']} ГБ."
    if arg == "gpu":
        g = st.get("gpus")
        if not g:
            return "Видеокарты NVIDIA тут нет."
        return " ".join(
            f"{x['name']}: {x['util_pct']}% загрузка, память {x['mem_used_mb']}/{x['mem_total_mb']} МБ, {x['temp_c']}°C."
            for x in g
            if "name" in x
        )
    if arg == "gpu_procs":
        return tools.gpu_processes()
    if arg == "temp":
        if shutil.which("sensors"):
            _, out = _run(["sensors"])
            temps = re.findall(r"(Package id 0|Tctl|Core 0|edge):\s+\+?([\d.]+)", out)
            if temps:
                return (
                    "Температура: "
                    + ", ".join(f"{n} {v}°C" for n, v in temps[:3])
                    + "."
                )
        g = st.get("gpus")
        return (
            f"Видеокарта {g[0]['temp_c']}°C."
            if g and "temp_c" in g[0]
            else "Датчики температуры не нашёл."
        )
    if arg == "uptime":
        return f"Работает {st.get('uptime_h', st.get('uptime'))} ч без перезагрузки."
    if arg == "ip":
        _, out = _run(
            ["hostname", "-I"] if not MAC else ["ipconfig", "getifaddr", "en0"]
        )
        return f"IP: {out.split()[0] if out else 'нет'}."
    if arg == "wifi":
        _, out = _run(
            ["nmcli", "-t", "-f", "active,ssid", "dev", "wifi"]
            if not MAC
            else ["networksetup", "-getairportnetwork", "en0"]
        )
        ssid = next(
            (
                line.split(":", 1)[1]
                for line in out.splitlines()
                if line.startswith("yes:")
            ),
            out,
        )
        return f"Wi-Fi: {ssid or 'не подключён'}."
    if arg == "top":
        _, out = _run(
            ["ps", "-eo", "comm,%cpu,%mem", "--sort=-%cpu"]
            if not MAC
            else ["ps", "-Ao", "comm,%cpu,%mem", "-r"]
        )
        rows = [r.split() for r in out.splitlines()[1:4]]
        return (
            "Больше всего грузят: "
            + "; ".join(f"{Path(r[0]).name} {r[-2]}% CPU" for r in rows if len(r) >= 3)
            + "."
        )
    if arg == "docker":
        _, out = _run(["docker", "ps", "--format", "{{.Names}}"])
        names = out.split()
        return (
            f"Работают контейнеры: {', '.join(names)}."
            if names
            else "Контейнеров не запущено."
        )
    if arg == "os":
        return f"{st['os']}."
    if arg == "who":
        _, out = _run(["who"])
        return out or "Никто не залогинен."
    # summary
    parts = [f"{st['host']}: работает {st.get('uptime_h', '?')} ч"]
    if isinstance(st.get("battery"), dict):
        parts.append(f"заряд {st['battery']['percent']}%")
    if st.get("memory_gb"):
        parts.append(f"память свободна {st['memory_gb']['available']} ГБ")
    parts.append(f"диск {st['disk_free_gb']} ГБ свободно")
    for g in st.get("gpus") or []:
        if "name" in g:
            parts.append(f"GPU {g['util_pct']}%, {g['temp_c']}°C")
    return ", ".join(parts) + "."


def fmt_dur(sec: int) -> str:
    if sec >= 3600:
        return f"{sec // 3600} ч {sec % 3600 // 60} мин".replace(" 0 мин", "")
    if sec >= 60:
        return f"{sec // 60} мин"
    return f"{sec} сек"


def count() -> int:
    """How many distinct spoken commands the table covers (for the README/tests)."""
    return 60 + len(KEYS) + len(SITES) + len(FOLDERS) + len(APPS) * 2


if __name__ == "__main__":
    print(count(), parse(" ".join(sys.argv[1:]) or "статус"))
