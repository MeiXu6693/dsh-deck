#!/bin/sh
# Debian 13 trixie first-run setup. Arguments:
#   phase (index|fetch|finish), can_switch (0|1), node archive path, node sha256,
#   node version, node ABI, mirror count, HTTPS mirror bases, packages...
set -eu
[ "$#" -ge 9 ] || exit 64
phase=$1
can_switch=$2
node_archive=$3
node_sha=$4
node_version=$5
node_abi=$6
count=$7
shift 7
[ "$#" -gt 0 ] || exit 64
case "$phase" in
    index|fetch|finish) ;;
    *) exit 64 ;;
esac
case "$can_switch" in
    0|1) ;;
    *) exit 64 ;;
esac
[ -f "$node_archive" ] || exit 64
case "$node_sha" in
    *[!0-9a-f]*|'') exit 64 ;;
esac
[ "${#node_sha}" -eq 64 ] || exit 64
case "$node_version" in *[!0-9.]*|'') exit 64 ;; esac
case "$node_abi" in *[!0-9]*|'') exit 64 ;; esac
case "$count" in 1|2|3|4) ;; *) exit 64 ;; esac
[ "$#" -gt "$count" ] || exit 64
export LC_ALL=C
main=/etc/apt/deck-main.list
security=/etc/apt/deck-security.list
: > "$main"
: > "$security"
priority=1
while [ "$priority" -le "$count" ]; do
    case "$1" in
        https://deb.debian.org|https://mirrors.tuna.tsinghua.edu.cn|https://mirrors.ustc.edu.cn|https://mirrors.aliyun.com) ;;
        *) exit 64 ;;
    esac
    printf '%s/debian/\tpriority:%d\n' "$1" "$priority" >> "$main"
    printf '%s/debian-security/\tpriority:%d\n' "$1" "$priority" >> "$security"
    priority=$((priority + 1))
    shift
done
chmod 644 "$main" "$security"
[ -f /usr/share/keyrings/debian-archive-keyring.pgp ] || exit 64
grep -q '^ID=debian$' /etc/os-release || exit 65
grep -q '^VERSION_ID="13"$' /etc/os-release || exit 65
mkdir -p /etc/apt/sources.list.d /etc/target /etc/profile.d /opt/deck-config \
    /opt/deck-dsh-home /workspace /tmp /root /run /usr/local/bin /usr/include \
    /var/cache/apt/archives/partial
chmod 1777 /tmp
cat > /etc/apt/sources.list.d/debian.sources <<'APT_SOURCES_EOF'
Types: deb
URIs: mirror+file:/etc/apt/deck-main.list
Suites: trixie trixie-updates
Components: main
Signed-By: /usr/share/keyrings/debian-archive-keyring.pgp

Types: deb
URIs: mirror+file:/etc/apt/deck-security.list
Suites: trixie-security
Components: main
Signed-By: /usr/share/keyrings/debian-archive-keyring.pgp
APT_SOURCES_EOF
export DEBIAN_FRONTEND=noninteractive
# The minimal image has no system CA bundle yet. Every apt step retains
# repository signature checks and uses Android system roots for HTTPS.
ca=/opt/deck/bootstrap-ca.pem
test -s "$ca" || exit 65
apt_log=/opt/deck/apt.log

classify_failure() {
    mode=$1
    log=$2
    if grep -Eqi 'Hash Sum mismatch|Hash mismatch|hash sum|File has unexpected size|Size mismatch' "$log"; then
        echo DECK_APT_FAIL integrity
        exit 65
    fi
    if grep -Eqi 'The following signatures|NO_PUBKEY|GPG error|is not signed|not signed|Clearsigned file isn.t valid|signature verification failed|Release file .* is not valid' "$log"; then
        echo DECK_APT_FAIL signature
        exit 65
    fi
    if grep -Eqi 'No space left on device|not enough free disk space' "$log"; then
        echo DECK_APT_FAIL disk
        exit 65
    fi
    if grep -Eqi 'Temporary failure|Could not resolve|Failed to fetch|Could not connect|Connection timed out|Network is unreachable|Unable to connect|Connection refused|Connection reset|Timeout was reached|Cannot initiate the connection|502  Bad Gateway|503  Service|504  Gateway' "$log"; then
        if [ "$mode" = finish ]; then
            echo DECK_APT_FAIL install
            exit 65
        fi
        echo DECK_APT_FAIL network
        exit 75
    fi
    if [ "$mode" = index ]; then
        echo DECK_APT_FAIL index
    elif [ "$mode" = finish ]; then
        echo DECK_APT_FAIL install
    else
        echo DECK_APT_FAIL config
    fi
    exit 65
}

if [ "$phase" = index ]; then
    apt-get -o Acquire::https::CaInfo="$ca" -o Acquire::Retries=1 \
        -o Acquire::https::Timeout=20 -o Acquire::Languages=none \
        update --error-on=any >"$apt_log" 2>&1 || classify_failure index "$apt_log"
    # Optional sample from the signed candidate record, never an install input.
    apt-cache --no-all-versions show gh:arm64 2>/dev/null |
        awk '/^Filename: / {file=$2} /^Size: / {size=$2}
             END {if (file && size) print "DECK_APT_SAMPLE", size, file}'
    echo DECK_APT_INDEXED
    exit 0
fi

# Only APT writes archives. Directory growth is a speed estimate, not a completion check.
cache_bytes() {
    du -sb /var/cache/apt/archives 2>/dev/null | cut -f1
}

if [ "$phase" = fetch ]; then
    echo DECK_APT_FETCH
    apt-get -o Acquire::https::CaInfo="$ca" -o Acquire::Retries=1 \
        -o Acquire::https::Timeout=20 -o Acquire::Languages=none -o APT::Status-Fd=3 \
        install --download-only -y --no-install-recommends "$@" 3>&1 >"$apt_log" 2>&1 &
    child=$!
    trap 'kill -TERM "$child" 2>/dev/null || :; wait "$child" || :; exit 75' HUP INT TERM
    prev=$(date +%s)
    last_progress=$prev
    bytes=$(cache_bytes)
    low_windows=0
    warmup=1
    retry=
    while kill -0 "$child" 2>/dev/null; do
        sleep 1
        now=$(date +%s)
        dt=$((now - prev))
        [ "$dt" -ge 10 ] || continue
        current=$(cache_bytes)
        if [ -z "$current" ] || [ -z "$bytes" ]; then
            bytes=$current
            prev=$now
            continue
        fi
        delta=$((current - bytes))
        prev=$now
        bytes=$current
        [ "$delta" -le 0 ] || last_progress=$now
        [ "$delta" -ge 0 ] || delta=0
        rate=$((delta / dt))
        echo "DECK_APT_RATE $rate"
        if [ "$warmup" = 1 ] || [ "$rate" -ge 131072 ]; then
            low_windows=0
            warmup=0
        else
            low_windows=$((low_windows + 1))
        fi
        if [ $((now - last_progress)) -ge 30 ]; then
            retry=stalled
        elif [ "$low_windows" -ge 2 ] && [ "$can_switch" = 1 ]; then
            retry=slow
        else
            continue
        fi
        kill -TERM "$child" 2>/dev/null || retry=
        break
    done
    status=0
    wait "$child" || status=$?
    trap - HUP INT TERM
    if [ "$status" -ne 0 ]; then
        if [ -n "$retry" ]; then
            echo "DECK_APT_RETRY $retry"
            exit 75
        fi
        classify_failure fetch "$apt_log"
    fi
    echo DECK_APT_DOWNLOADED
    exit 0
fi

if [ "$phase" = finish ]; then
    echo DECK_APT_UNPACK
    if ! apt-get -o Acquire::Languages=none -o Acquire::Retries=1 \
        install --no-download -y --no-install-recommends "$@" >"$apt_log" 2>&1; then
        classify_failure finish "$apt_log"
    fi
    echo DECK_APT_INSTALLED
    test -s /etc/ssl/certs/ca-certificates.crt || exit 65
    rm -f "$ca"
    printf '%s  %s\n' "$node_sha" "$node_archive" | /usr/bin/sha256sum -c - >/dev/null || exit 71
    mkdir -p /usr/local/node
    /usr/bin/tar -xJf "$node_archive" -C /usr/local/node --strip-components=1 || exit 71
    rm -f "$node_archive" /usr/local/node/bin/npm /usr/local/node/bin/npx /usr/local/node/bin/corepack
    rm -rf /usr/local/node/lib/node_modules/npm /usr/local/node/lib/node_modules/corepack
    chmod 755 /usr/local/node/bin/node || exit 71
    ln -sf /usr/local/node/bin/node /usr/bin/node
    mkdir -p /usr/include
    if [ -d /usr/local/node/include/node ]; then
        ln -sfn /usr/local/node/include/node /usr/include/node
    fi
    got=$(/usr/bin/node -p 'process.version+"/"+process.versions.modules+"/"+process.arch')
    [ "$got" = "v${node_version}/${node_abi}/arm64" ] || exit 71
    glibc=$(/usr/bin/node -p 'process.report.getReport().header.glibcVersionRuntime')
    case "$glibc" in 2.*) ;; *) exit 71 ;; esac
    for tool in node bash git gh rg python3 tar timeout curl jq bwrap; do
        command -v "$tool" >/dev/null || { echo "DECK_TOOL_MISSING $tool"; exit 66; }
    done
    /usr/bin/git --version >/dev/null || exit 66
    /usr/bin/gh --version >/dev/null || exit 66
    /usr/bin/rg --version >/dev/null || exit 66
    /usr/bin/curl --version >/dev/null || exit 66
    /usr/bin/jq --version >/dev/null || exit 66
    /bin/bash --version >/dev/null || exit 66
    /usr/bin/python3 --version >/dev/null || exit 66
    /usr/bin/tar --version >/dev/null || exit 66
    /usr/bin/timeout --version >/dev/null || exit 66
    for tool in npm npx pnpm dsh; do
        if command -v "$tool" >/dev/null; then
            echo "DECK_UNEXPECTED $tool"
            exit 67
        fi
    done
    python3 -B -c 'import PIL, pypdf' || exit 68
    command -v bwrap >/dev/null || { echo DECK_BWRAP_MISSING; exit 69; }
    /usr/bin/node -e 'const {spawnSync}=require("node:child_process");const args=["--ro-bind","/","/","--dev","/dev","--unshare-pid","--proc","/proc","--die-with-parent","--","true"];const r=spawnSync("bwrap",args,{timeout:5000,stdio:"ignore"});process.exit(r.status===0?0:1)' >/dev/null 2>&1 || { echo DECK_BWRAP_UNAVAILABLE; exit 70; }
    echo DECK_BWRAP_OK
    apt-get clean
    echo DECK_DEBIAN_OK
    exit 0
fi

exit 64
