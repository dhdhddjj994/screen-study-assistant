#!/system/bin/sh
# Optional boot-time autostart of the stealth daemon.
# Disabled unless daemon.conf contains ENABLE=1. The app normally launches its
# own daemon instance on demand with a random port/token.
MODDIR=${0%/*}
BIN="$MODDIR/stealth_daemon"
CONF="$MODDIR/daemon.conf"

[ -f "$BIN" ] || exit 0
[ -f "$CONF" ] || exit 0
. "$CONF" 2>/dev/null
[ "$ENABLE" = "1" ] || exit 0

PORT=${PORT:-42077}
TOKEN=${TOKEN:-screenstudy}
exec "$BIN" --port "$PORT" --token "$TOKEN"
