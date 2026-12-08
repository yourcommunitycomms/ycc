#!/bin/sh
# Installs the YCC team message cache as a startup service on this computer (the host, not inside Docker:
# it must hear the WiFi broadcasts). Raspberry Pi OS (arm) and x86 Debian / Ubuntu; works with the Docker
# setup (NOMAD-SETUP.md) and the plain systemd one (PI-SETUP.md).
#
#   sudo sh install-ycc-cache.sh [store folder]      install or update, then start it (and at every boot)
#   sudo sh install-ycc-cache.sh --uninstall          stop and remove the service (the cached data is kept)
#
# The store folder is the one the YCC file server keeps its files in (it holds the YCC folder). Without it the
# script looks for the Docker container's /data folder, /etc/ycc-files.env, then the usual places.
set -e
VERSION=1.3
DIR=/opt/ycc-cache
UNIT=/etc/systemd/system/ycc-cache.service

if [ "$(id -u)" != 0 ]; then
    echo "Run it with sudo: sudo sh $0 $*"
    exit 1
fi

if [ "$1" = "--uninstall" ]; then
    systemctl disable --now ycc-cache.service ycc-cache-control.path 2>/dev/null || true
    rm -f "$UNIT" /etc/systemd/system/ycc-cache-control.path /etc/systemd/system/ycc-cache-control.service
    systemctl daemon-reload
    for f in $(cat "$DIR/store" 2>/dev/null); do rm -f "$f/.ycc_cache_installed.json"; done
    rm -rf "$DIR"
    echo "Removed. The cached messages stay in <store>/.ycc_cache (delete that folder to remove them too)."
    exit 0
fi

ARCH=$(uname -m)
case "$ARCH" in
    aarch64|arm64|armv7l|armv6l) KIND="Raspberry Pi / ARM ($ARCH)" ;;
    x86_64|amd64|i386|i686) KIND="x86 ($ARCH)" ;;
    *) KIND="$ARCH (untested, Python only so it should work)" ;;
esac
echo "YCC team cache $VERSION installer on $KIND"

# ---- Python 3 (standard library only; python3-cryptography is optional, for faster encryption) ----
if ! command -v python3 >/dev/null 2>&1 || ! python3 -c "import sqlite3" >/dev/null 2>&1; then
    if command -v apt-get >/dev/null 2>&1; then
        apt-get update && apt-get install -y python3
    else
        echo "Python 3 (with sqlite3) is needed. Install it, then run this again."
        exit 1
    fi
fi
if ! python3 -c "import cryptography" >/dev/null 2>&1 && command -v apt-get >/dev/null 2>&1; then
    apt-get install -y python3-cryptography >/dev/null 2>&1 || echo "(python3-cryptography not installed: the built-in AES is used, which is fine for a small team)"
fi
PY=$(command -v python3)

# ---- the store folder ----
STORE="$1"
if [ -z "$STORE" ] && command -v docker >/dev/null 2>&1; then
    for c in $(docker ps --format '{{.Names}}' 2>/dev/null); do
        src=$(docker inspect -f '{{range .Mounts}}{{if eq .Destination "/data"}}{{.Source}}{{end}}{{end}}' "$c" 2>/dev/null || true)
        if [ -n "$src" ] && [ -d "$src/YCC" ]; then STORE="$src"; echo "Found the store of Docker container $c: $STORE"; break; fi
    done
fi
if [ -z "$STORE" ] && [ -f /etc/ycc-files.env ]; then
    STORE=$(sed -n 's/^YCC_ROOT=//p' /etc/ycc-files.env | head -1)
fi
if [ -z "$STORE" ]; then
    for d in /opt/project-nomad/storage/ycc-files /srv/ycc-files /opt/ycc-files/data /var/lib/ycc-files; do
        if [ -d "$d/YCC" ]; then STORE="$d"; break; fi
    done
fi
if [ -z "$STORE" ] || [ ! -d "$STORE" ]; then
    echo "Could not find the store folder. Run: sudo sh $0 /path/to/store   (the folder that holds YCC)"
    exit 1
fi
STORE=$(cd "$STORE" && pwd)
echo "Store: $STORE"

# ---- the program files ----
mkdir -p "$DIR"
HERE=$(cd "$(dirname "$0")" && pwd)
# @@PAYLOAD@@
if [ -z "$EMBEDDED" ]; then
    if [ ! -f "$HERE/ycc_cache.py" ]; then
        echo "ycc_cache.py is not next to this script. Run it from the server's cache folder, or download the"
        echo "installer from the admin page (Team cache tab)."
        exit 1
    fi
    cp "$HERE/ycc_cache.py" "$DIR/"
    if [ -f "$HERE/yccrypto.py" ]; then cp "$HERE/yccrypto.py" "$DIR/"; else cp "$HERE/../bridge/yccrypto.py" "$DIR/"; fi
fi
cat > "$DIR/control.sh" <<'EOF'
#!/bin/sh
# Start / stop / restart asked for by the admin page (it writes the word into <store>/.ycc_cache_ctl).
F="$1/.ycc_cache_ctl"
[ -f "$F" ] || exit 0
A=$(head -c 16 "$F" | tr -cd 'a-z')
rm -f "$F"
case "$A" in
    start|stop|restart) systemctl "$A" ycc-cache.service ;;
esac
EOF
chmod 755 "$DIR/control.sh"
echo "$STORE" > "$DIR/store"
"$PY" "$DIR/ycc_cache.py" --self-test

# ---- services ----
cat > "$UNIT" <<EOF
[Unit]
Description=YCC team message cache (store-and-forward member for small teams)
After=network-online.target
Wants=network-online.target

[Service]
ExecStart=$PY -u $DIR/ycc_cache.py $STORE
Restart=always
RestartSec=5
NoNewPrivileges=yes
PrivateTmp=yes
ProtectSystem=full

[Install]
WantedBy=multi-user.target
EOF
cat > /etc/systemd/system/ycc-cache-control.path <<EOF
[Unit]
Description=Start/stop requests for the YCC team cache from the admin page

[Path]
PathExists=$STORE/.ycc_cache_ctl

[Install]
WantedBy=multi-user.target
EOF
cat > /etc/systemd/system/ycc-cache-control.service <<EOF
[Unit]
Description=Carry out a start/stop request for the YCC team cache

[Service]
Type=oneshot
ExecStart=/bin/sh $DIR/control.sh $STORE
EOF
printf '{"version": "%s", "arch": "%s", "time": %s, "dir": "%s"}\n' "$VERSION" "$ARCH" "$(date +%s)" "$DIR" > "$STORE/.ycc_cache_installed.json"
chmod 644 "$STORE/.ycc_cache_installed.json"
systemctl daemon-reload
systemctl enable ycc-cache.service ycc-cache-control.path >/dev/null 2>&1
systemctl restart ycc-cache.service
systemctl restart ycc-cache-control.path
sleep 2
systemctl --no-pager status ycc-cache.service | head -5 || true
if command -v ufw >/dev/null 2>&1 && ufw status 2>/dev/null | grep -q "Status: active"; then
    echo "ufw is on: allow the phones' radio port with  sudo ufw allow 47474/udp"
fi
echo "Installed and running (it also starts at boot). Add the channels to watch on the admin page: Team cache tab."
