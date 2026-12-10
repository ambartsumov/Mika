#!/usr/bin/env bash
# Mika Plus: выдать установленной Mika все разрешения и доступы одной командой по ADB.
# Запуск: телефон подключён (adb devices показывает его), Mika Plus установлена.
#   tools/plus/full-access.sh            — com.wangzan101.mika
#   tools/plus/full-access.sh <пакет>    — другой пакет (например .dev)
# Каждая строка независима: что не применилось на этой прошивке — пишется «пропущено», остальное идёт дальше.
set -uo pipefail
PKG="${1:-com.wangzan101.mika}"
ADB="${ADB:-adb}"

sh_() { "$ADB" shell "$@" 2>&1; }
step() { # step <описание> <команда adb shell...>
  local what="$1"; shift
  local out; out=$(sh_ "$@")
  if [[ -z "$out" || "$out" == *Success* ]]; then echo "ok        $what"; else echo "пропущено $what — ${out//$'\n'/ }"; fi
}

"$ADB" get-state >/dev/null || { echo "телефон не подключён по adb"; exit 1; }
sh_ pm path "$PKG" | grep -q package: || { echo "$PKG не установлен"; exit 1; }
echo "== $PKG на $("$ADB" shell getprop ro.product.model | tr -d '\r') (Android $("$ADB" shell getprop ro.build.version.release | tr -d '\r'))"

# --- обычные разрешения (runtime) ---
for p in RECORD_AUDIO CAMERA POST_NOTIFICATIONS \
         ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION ACCESS_BACKGROUND_LOCATION \
         READ_CONTACTS WRITE_CONTACTS READ_CALENDAR WRITE_CALENDAR \
         READ_PHONE_STATE CALL_PHONE READ_CALL_LOG WRITE_CALL_LOG \
         READ_SMS SEND_SMS RECEIVE_SMS \
         READ_MEDIA_AUDIO READ_MEDIA_IMAGES READ_MEDIA_VIDEO; do
  step "$p" pm grant "$PKG" "android.permission.$p"
done
for p in READ_STEPS READ_DISTANCE READ_EXERCISE READ_HEART_RATE READ_SLEEP READ_ACTIVE_CALORIES_BURNED \
         READ_TOTAL_CALORIES_BURNED READ_WEIGHT WRITE_STEPS WRITE_DISTANCE WRITE_WEIGHT WRITE_ACTIVE_CALORIES_BURNED; do
  step "health.$p" pm grant "$PKG" "android.permission.health.$p"
done

# --- особые доступы (appops) ---
step "поверх других окон"            appops set "$PKG" SYSTEM_ALERT_WINDOW allow
step "точные будильники"             appops set "$PKG" SCHEDULE_EXACT_ALARM allow
step "полноэкранные уведомления"     appops set "$PKG" USE_FULL_SCREEN_INTENT allow
step "установка APK (автообновление)" appops set "$PKG" REQUEST_INSTALL_PACKAGES allow
step "статистика использования"      appops set "$PKG" GET_USAGE_STATS allow
step "работа в фоне"                 appops set "$PKG" RUN_ANY_IN_BACKGROUND allow
step "запуск в фоне"                 appops set "$PKG" RUN_IN_BACKGROUND allow
step "микрофон в фоне"               appops set "$PKG" RECORD_AUDIO allow

# --- батарея: без ограничений (Samsung иначе усыпляет «Эй, Мика») ---
step "без оптимизации батареи"       dumpsys deviceidle whitelist "+$PKG"
step "standby bucket = active"       am set-standby-bucket "$PKG" active

# --- роли ---
step "ассистент по умолчанию"        cmd role add-role-holder android.app.role.ASSISTANT "$PKG"

# --- служба специальных возможностей (управление экраном) ---
A11Y="$PKG/com.wangzan101.mika.a11y.MikaAccessibilityService"
cur=$(sh_ settings get secure enabled_accessibility_services | tr -d '\r')
if [[ "$cur" == *"$A11Y"* ]]; then echo "ok        спец. возможности (уже включено)"
else
  [[ -z "$cur" || "$cur" == null ]] && new="$A11Y" || new="$cur:$A11Y"
  step "спец. возможности"           settings put secure enabled_accessibility_services "$new"
  step "спец. возможности: включить" settings put secure accessibility_enabled 1
fi

# --- проверка ---
echo
echo "== итог"
sh_ cmd role get-role-holders android.app.role.ASSISTANT | sed 's/^/ассистент: /'
sh_ dumpsys deviceidle whitelist | grep -q "$PKG" && echo "батарея: без ограничений" || echo "батарея: НЕ в белом списке"
sh_ settings get secure enabled_accessibility_services | tr ':' '\n' | grep -q MikaAccessibilityService && echo "спец. возможности: включены" || echo "спец. возможности: выключены"
echo
echo "Вручную (Android не даёт сделать это по adb без root):"
echo " • Samsung: Настройки → Приложения → Mika → Батарея → «Без ограничений» (проверь, что стоит)"
echo " • Samsung: Обслуживание устройства → Батарея → Ограничения фона → убрать Mika из «спящих»"
echo " • в Mika: Настройки → Телефон → «Встроенный помощник» → подключить заново (беспроводная отладка)"
