#!/bin/sh
# Debian 13 trixie first-run setup. Arguments:
#   phase (plan|fetch|finish), can_switch (0|1), node archive path, node sha256,
#   node version, node ABI, apt main, apt security, packages...
set -eu
[ "$#" -ge 9 ] || exit 64
phase=$1
can_switch=$2
node_archive=$3
node_sha=$4
node_version=$5
node_abi=$6
apt_main=$7
apt_security=$8
shift 8
[ "$#" -gt 0 ] || exit 64
case "$phase" in
    plan|fetch|finish) ;;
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
case "$apt_main" in
    https://deb.debian.org/debian|https://mirrors.tuna.tsinghua.edu.cn/debian|https://mirrors.ustc.edu.cn/debian|https://mirrors.aliyun.com/debian) ;;
    *) exit 64 ;;
esac
[ "$apt_security" = "$apt_main-security" ] || exit 64
[ -f /usr/share/keyrings/debian-archive-keyring.pgp ] || exit 64
grep -q '^ID=debian$' /etc/os-release || exit 65
grep -q '^VERSION_ID="13"$' /etc/os-release || exit 65
mkdir -p /etc/apt/sources.list.d /etc/target /etc/profile.d /opt/deck-config \
    /opt/deck-dsh-home /workspace /tmp /root /run /usr/local/bin /usr/include \
    /var/cache/apt/archives/partial
chmod 1777 /tmp
cat > /etc/apt/sources.list.d/debian.sources <<'APT_SOURCES_EOF'
Types: deb
URIs: __APT_MAIN__
Suites: trixie trixie-updates
Components: main
Signed-By: /usr/share/keyrings/debian-archive-keyring.pgp

Types: deb
URIs: __APT_SECURITY__
Suites: trixie-security
Components: main
Signed-By: /usr/share/keyrings/debian-archive-keyring.pgp
APT_SOURCES_EOF
sed -i "s|__APT_MAIN__|$apt_main|; s|__APT_SECURITY__|$apt_security|" /etc/apt/sources.list.d/debian.sources
export DEBIAN_FRONTEND=noninteractive
# The minimal image has no system CA bundle yet. Every apt step retains
# repository signature checks and uses Android system roots for HTTPS.
ca=/opt/deck/bootstrap-ca.pem
test -s "$ca" || exit 65
plan_file=/opt/deck/apt-plan
apt_log=/opt/deck/apt.log

# A slow connection must not hold the whole installation. All apt calls use
# the same HTTPS timeout/retry policy; the fetch phase supervises only the
# download-only child it started below and waits for that child before exit.
fetch() {
    apt-get -o Acquire::https::CaInfo="$ca" -o Acquire::Retries=1 \
        -o Acquire::https::Timeout=20 -o Acquire::Languages=none "$@"
}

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
        echo DECK_APT_RETRY network
        exit 75
    fi
    if [ "$mode" = plan ]; then
        echo DECK_APT_FAIL index
    elif [ "$mode" = finish ]; then
        echo DECK_APT_FAIL install
    else
        echo DECK_APT_FAIL config
    fi
    exit 65
}

# Sum only files in the current signed plan, counting a complete archive once
# and clamping partial files to the expected package size. Variables: m_*.
measure() {
    m_bytes=0
    m_done=0
    m_total=0
    m_pkgs=0
    while read -r size name rel; do
        [ -n "$size" ] || continue
        case "$size" in *[!0-9]*|'') exit 65 ;; esac
        m_pkgs=$((m_pkgs + 1))
        m_total=$((m_total + size))
        c=0
        p=0
        if [ -f "/var/cache/apt/archives/$name" ]; then
            c=$(stat -c %s "/var/cache/apt/archives/$name" 2>/dev/null || echo 0)
        fi
        if [ -f "/var/cache/apt/archives/partial/$name" ]; then
            p=$(stat -c %s "/var/cache/apt/archives/partial/$name" 2>/dev/null || echo 0)
        fi
        if [ "$c" = "$size" ]; then
            m_bytes=$((m_bytes + size))
            m_done=$((m_done + 1))
        else
            v=$c
            if [ "$v" -gt "$size" ]; then
                v=$size
            fi
            if [ "$p" -gt 0 ]; then
                if [ $((v + p)) -le "$size" ]; then
                    v=$((v + p))
                else
                    v=$size
                fi
            fi
            m_bytes=$((m_bytes + v))
        fi
    done < "$plan_file"
}

child=
stop_child() {
    kill -TERM "$child" 2>/dev/null || true
    n=0
    while kill -0 "$child" 2>/dev/null && [ "$n" -lt 5 ]; do
        sleep 1
        n=$((n + 1))
    done
    if kill -0 "$child" 2>/dev/null; then
        kill -KILL "$child" 2>/dev/null || true
    fi
    wait "$child" 2>/dev/null || true
}

if [ "$phase" = plan ]; then
    echo DECK_APT_START
    echo "DECK_APT_PROGRESS INDEX 0 -1 0 -1 -1"
    rm -f "$plan_file" "$plan_file.raw"
    if ! fetch update --error-on=any >"$apt_log" 2>&1; then
        classify_failure plan "$apt_log"
    fi
    if ! fetch install --download-only --print-uris -y --no-install-recommends "$@" >"$plan_file.raw" 2>"$apt_log"; then
        classify_failure plan "$apt_log"
    fi
    : > "$plan_file"
    main_prefix="$apt_main/pool/"
    sec_prefix="$apt_security/pool/"
    while read -r token name size rest; do
        case "$token" in
            \'https://*\') ;;
            *) continue ;;
        esac
        uri=${token#\'}
        uri=${uri%\'}
        case "$size" in *[!0-9]*|'') exit 65 ;; esac
        [ "$size" -gt 0 ] || exit 65
        case "$name" in
            *[!A-Za-z0-9+._~:%-]*|'') exit 65 ;;
        esac
        case "$name" in *.deb) ;; *) exit 65 ;; esac
        case "$uri" in
            "$main_prefix"*) rel="debian/pool/${uri#"$main_prefix"}" ;;
            "$sec_prefix"*) rel="debian-security/pool/${uri#"$sec_prefix"}" ;;
            *) exit 65 ;;
        esac
        case "$rel" in
            *..*|*\\*|*\?*|*#*|*' '*) exit 65 ;;
            *%2[fF]*|*%5[cC]*|*%2[eE]*|*%00*) exit 65 ;;
        esac
        [ "$rel" != "" ] || exit 65
        [ "${rel##*/}" = "$name" ] || exit 65
        printf '%s %s %s\n' "$size" "$name" "$rel" >> "$plan_file"
    done < "$plan_file.raw"
    rm -f "$plan_file.raw"
    [ -s "$plan_file" ] || exit 65
    echo "DECK_APT_PROGRESS PROBE 0 -1 0 -1 -1"
    while read -r size name rel; do
        echo "DECK_APT_PLAN $size $name $rel"
    done < "$plan_file"
    exit 0
fi

if [ "$phase" = fetch ]; then
    [ -f "$plan_file" ] && [ -s "$plan_file" ] || exit 65
    echo DECK_APT_FETCH
    measure
    total=$m_total
    pkgs=$m_pkgs
    bytes=$m_bytes
    done=$m_done
    [ "$total" -gt 0 ] && [ "$pkgs" -gt 0 ] || exit 65
    rm -f /opt/deck/apt-downloaded
    # Keep the direct apt-get PID (not a shell wrapper) so TERM reaches the
    # single process that owns this download and wait confirms its exit.
    apt-get -o Acquire::https::CaInfo="$ca" -o Acquire::Retries=1 \
        -o Acquire::https::Timeout=20 -o Acquire::Languages=none \
        install --download-only -y --no-install-recommends "$@" >"$apt_log" 2>&1 &
    child=$!
    start=$(date +%s)
    prev_time=$start
    prev_bytes=$bytes
    last_progress=$start
    last_rate=0
    windows_started=0
    win_time=$start
    win_bytes=$bytes
    low_windows=0
    slow_notified=0
    echo "DECK_APT_PROGRESS FETCH $bytes $total $done $pkgs 0"
    while kill -0 "$child" 2>/dev/null; do
        sleep 1
        if ! kill -0 "$child" 2>/dev/null; then
            break
        fi
        now=$(date +%s)
        measure
        bytes=$m_bytes
        total=$m_total
        done=$m_done
        pkgs=$m_pkgs
        dt=$((now - prev_time))
        [ "$dt" -gt 0 ] || dt=1
        delta=$((bytes - prev_bytes))
        [ "$delta" -ge 0 ] || delta=0
        rate=$((delta / dt))
        last_rate=$rate
        if [ "$bytes" -ne "$prev_bytes" ]; then
            last_progress=$now
        fi
        prev_time=$now
        prev_bytes=$bytes
        echo "DECK_APT_PROGRESS FETCH $bytes $total $done $pkgs $rate"
        if [ "$bytes" -ge "$total" ]; then
            low_windows=0
            slow_notified=0
            last_progress=$now
            continue
        fi
        if [ $((now - last_progress)) -ge 30 ]; then
            echo DECK_APT_RETRY stalled
            stop_child
            exit 75
        fi
        if [ $((now - start)) -ge 10 ]; then
            if [ "$windows_started" = 0 ]; then
                windows_started=1
                win_time=$now
                win_bytes=$bytes
            elif [ $((now - win_time)) -ge 10 ]; then
                win_delta=$((bytes - win_bytes))
                [ "$win_delta" -ge 0 ] || win_delta=0
                if [ "$win_delta" -lt $((131072 * (now - win_time))) ]; then
                    low_windows=$((low_windows + 1))
                else
                    low_windows=0
                    slow_notified=0
                fi
                win_time=$now
                win_bytes=$bytes
                if [ "$low_windows" -ge 2 ] && [ "$slow_notified" = 0 ]; then
                    echo DECK_APT_RETRY slow
                    slow_notified=1
                    if [ "$can_switch" = 1 ]; then
                        stop_child
                        exit 75
                    fi
                fi
            fi
        fi
    done
    rc=0
    wait "$child" || rc=$?
    if [ "$rc" -eq 0 ]; then
        measure
        echo "DECK_APT_PROGRESS FETCH $m_bytes $m_total $m_done $m_pkgs $last_rate"
        echo DECK_APT_DOWNLOADED
        exit 0
    fi
    classify_failure fetch "$apt_log"
fi

if [ "$phase" = finish ]; then
    [ -f "$plan_file" ] && [ -s "$plan_file" ] || exit 65
    echo DECK_APT_UNPACK
    measure
    pkgs=$m_pkgs
    echo "DECK_APT_PROGRESS UNPACK 0 -1 0 $pkgs -1"
    if ! apt-get -o Acquire::Languages=none -o Acquire::Retries=1 \
        install --no-download -y --no-install-recommends "$@" >"$apt_log" 2>&1; then
        classify_failure finish "$apt_log"
    fi
    echo "DECK_APT_PROGRESS UNPACK 0 -1 $pkgs $pkgs -1"
    echo DECK_APT_INSTALLED
    test -s /etc/ssl/certs/ca-certificates.crt || exit 65
    rm -f "$ca"
    echo "DECK_APT_PROGRESS VERIFY 0 -1 $pkgs $pkgs -1"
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
