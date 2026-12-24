
#!/system/bin/sh
# Install LiveSub AI as a privileged system application.
# Only adds new files. Never overwrites existing system files.
set -eu

PACKAGE='com.womomo8.livesub'
APP_DIR='/system/priv-app/LiveSubAI'
APP_APK="$APP_DIR/LiveSubAI.apk"
PERMISSION_DIR='/system/etc/permissions'
PERMISSION_FILE="$PERMISSION_DIR/privapp-permissions-livesub-ai.xml"

fail() {
    echo "ERROR: $*" >&2
    exit 1
}

[ "$(id -u)" = '0' ] || fail 'Must run as root (use su --mount-master).'
command -v pm >/dev/null 2>&1 || fail 'pm command not found.'
command -v mount >/dev/null 2>&1 || fail 'mount command not found.'
command -v df >/dev/null 2>&1 || fail 'df command not found.'

# Reuse the exact installed APK to preserve its signing identity.
APK_LINE="$(pm path "$PACKAGE" 2>/dev/null | head -n 1 || true)"
case "$APK_LINE" in
    package:/*) SOURCE_APK="${APK_LINE#package:}" ;;
    *) fail "PackageManager did not return an installed APK for $PACKAGE." ;;
esac

[ -f "$SOURCE_APK" ] || fail "Installed APK not found: $SOURCE_APK"
[ -d /system/priv-app ] || fail '/system/priv-app does not exist.'
[ -d "$PERMISSION_DIR" ] || fail '/system/etc/permissions does not exist.'

# Never overwrite an existing application directory or permission XML.
if [ -e "$APP_DIR" ] && [ ! -f "$APP_APK" ]; then
    fail "$APP_DIR already exists; refusing to alter it."
fi

if [ -e "$APP_APK" ] && ! cmp -s "$SOURCE_APK" "$APP_APK"; then
    fail "$APP_APK already exists with different contents."
fi

EXPECTED_XML="$(cat <<'XML'
<?xml version="1.0" encoding="utf-8"?>
<permissions>
    <privapp-permissions package="com.womomo8.livesub">
        <permission name="android.permission.MODIFY_AUDIO_ROUTING" />
        <permission name="android.permission.CAPTURE_AUDIO_OUTPUT" />
    </privapp-permissions>
</permissions>
XML
)"

if [ -e "$PERMISSION_FILE" ]; then
    EXISTING_XML="$(cat "$PERMISSION_FILE")"
    [ "$EXISTING_XML" = "$EXPECTED_XML" ] ||
        fail "$PERMISSION_FILE already exists with different contents."
fi

APK_BYTES="$(wc -c < "$SOURCE_APK" | tr -d ' ')"
AVAILABLE_KB="$(df -k /system | tail -n 1 | awk '{print $4}')"

case "$AVAILABLE_KB" in
    ''|*[!0-9]*) fail 'Could not determine available /system space.' ;;
esac

REQUIRED_KB=$(( (APK_BYTES + 1023) / 1024 + 1024 ))

[ "$AVAILABLE_KB" -ge "$REQUIRED_KB" ] ||
    fail "Insufficient /system space: available ${AVAILABLE_KB}KB, required ${REQUIRED_KB}KB."

# Do not change anything unless /system can be remounted writable.
mount -o remount,rw /system ||
    fail 'Could not remount /system read-write; no files were changed.'

APP_DIR_CREATED=0
APK_CREATED=0
XML_CREATED=0

restore_system_ro() {
    mount -o remount,ro /system >/dev/null 2>&1 || true
}

rollback_new_files() {
    [ -z "${TEMP_XML:-}" ] || rm -f "$TEMP_XML"
    [ -z "${TEMP_APK:-}" ] || rm -f "$TEMP_APK"

    [ "$XML_CREATED" -eq 0 ] || rm -f "$PERMISSION_FILE"
    [ "$APK_CREATED" -eq 0 ] || rm -f "$APP_APK"

    if [ "$APP_DIR_CREATED" -eq 1 ]; then
        rmdir "$APP_DIR" >/dev/null 2>&1 || true
    fi

    restore_system_ro
}

trap 'rollback_new_files' EXIT
trap 'exit 1' HUP INT TERM

if [ ! -d "$APP_DIR" ]; then
    mkdir -p "$APP_DIR"
    APP_DIR_CREATED=1
fi

if [ ! -f "$APP_APK" ]; then
    TEMP_APK="$APP_DIR/.LiveSubAI.apk.tmp"
    cp "$SOURCE_APK" "$TEMP_APK"
    chown 0:0 "$TEMP_APK"
    chmod 0644 "$TEMP_APK"
    mv "$TEMP_APK" "$APP_APK"
    APK_CREATED=1
fi

if [ ! -f "$PERMISSION_FILE" ]; then
    TEMP_XML="$PERMISSION_FILE.tmp"
    printf '%s\n' "$EXPECTED_XML" > "$TEMP_XML"
    chown 0:0 "$TEMP_XML"
    chmod 0644 "$TEMP_XML"
    mv "$TEMP_XML" "$PERMISSION_FILE"
    XML_CREATED=1
fi

if command -v restorecon >/dev/null 2>&1; then
    restorecon "$APP_DIR" "$APP_APK" "$PERMISSION_FILE" \
        >/dev/null 2>&1 || true
fi

sync

mount -o remount,ro /system ||
    fail 'Could not remount /system read-only; rollback will remove the new files and retry.'

trap - EXIT HUP INT TERM

[ -s "$APP_APK" ] || fail 'Installed system APK is missing or empty.'
[ -s "$PERMISSION_FILE" ] || fail 'Permission XML is missing or empty.'

echo 'SUCCESS: LiveSub AI APK and privileged permission allowlist installed.'
echo "System APK: $APP_APK"
echo "Permission XML: $PERMISSION_FILE"
echo 'Reboot once so PackageManager can scan the privileged app.'
echo 'RECORD_AUDIO remains a runtime permission.'
