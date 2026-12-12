import pytest

from pc_commands import Cmd, parse

CASES = {
    "на компе пауза": Cmd("media", "pause"),
    "Мика, на ноуте следующий трек": Cmd("media", "next"),
    "на компе громкость 40": Cmd("volume", "set", {"level": 40}),
    "громче": Cmd("volume", "up"),
    "выключи звук": Cmd("volume", "mute"),
    "заблокируй ноут": Cmd("power", "lock"),
    "выключи комп": Cmd("power", "shutdown"),
    "отмени выключение": Cmd("power", "cancel"),
    "погаси экран": Cmd("power", "screen_off"),
    "темная тема": Cmd("theme", "dark"),
    "включи ночной свет": Cmd("nightlight", "on"),
    "статус": Cmd("info", "summary"),
    "как там комп": Cmd("info", "summary"),
    "на рабочем что обучается": Cmd("info", "gpu_procs"),
    "видеокарта": Cmd("info", "gpu"),
    "сколько места на диске": Cmd("info", "disk"),
    "что в буфере": Cmd("clipboard", "read"),
    "напечатай Привет, Мир": Cmd("type", "Привет, Мир"),
    "таймер на 5 минут": Cmd("timer", "300"),
    "сделай скриншот": Cmd("screenshot"),
    "открой загрузки": Cmd("folder", "Downloads"),
    "загугли рецепт плова": Cmd("url", "https://www.google.com/search?q=рецепт+плова".replace("рецепт+плова", "%D1%80%D0%B5%D1%86%D0%B5%D0%BF%D1%82+%D0%BF%D0%BB%D0%BE%D0%B2%D0%B0")),
    "открой ютуб": Cmd("url", "https://youtube.com"),
    "открой github.com": Cmd("url", "https://github.com"),
    "новая вкладка": Cmd("keys", "ctrl+t"),
    "закрой окно": Cmd("keys", "alt+f4"),
    "нажми ctrl+shift+t": Cmd("keys", "ctrl+shift+t"),
    "прокрути вниз": Cmd("scroll", "5"),
    "открой телеграм": Cmd("launch", "telegram"),
    "закрой спотифай": Cmd("close", "spotify"),
}


@pytest.mark.parametrize(("phrase", "want"), CASES.items())
def test_parse(phrase, want):
    assert parse(phrase) == want


@pytest.mark.parametrize("q", ["как написать резюме", "расскажи анекдот", "что такое видеокарта rtx", "почему комп тормозит",
                               "открой мне секрет", "напомни купить хлеб"])
def test_questions_go_to_model(q):
    assert parse(q) is None


def test_at_least_100_commands():
    from pc_commands import APPS, FOLDERS, KEYS, SITES

    phrases = ([f"открой {a}" for a in APPS] + [f"закрой {a}" for a in APPS] + [f"открой {f}" for f in FOLDERS] +
               [f"открой {s}" for s in SITES] + list(CASES))
    understood = sum(parse(p) is not None for p in phrases) + len(KEYS)
    assert understood >= 150
