#!/bin/sh
# Debian 13 trixie first-run setup. Arguments:
#   node archive path, node sha256, node version, node ABI, apt main, apt security, packages...
set -eu
[ "$#" -ge 6 ] || exit 64
node_archive=$1
node_sha=$2
node_version=$3
node_abi=$4
apt_main=$5
apt_security=$6
shift 6
[ "$#" -gt 0 ] || exit 64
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
mkdir -p /etc/target /etc/profile.d /opt/deck-config /opt/deck-dsh-home /workspace /tmp /root /run /usr/local/bin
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
# The minimal image has no system CA bundle yet. Both apt steps retain
# repository signature checks and use Android system roots for HTTPS.
ca=/opt/deck/bootstrap-ca.pem
test -s "$ca" || exit 65
echo DECK_APT_START
# A busy connection must not lose its progress just because the mirror is slow.
# Let APT time out stalled requests. Switch sources only before running dpkg.
fetch() {
    apt-get -o Acquire::https::CaInfo="$ca" -o Acquire::Retries=1 \
        -o Acquire::https::Timeout=20 -o Acquire::Languages=none "$@"
}
fetch update --error-on=any || exit 75
echo DECK_APT_FETCH
fetch install --download-only -y --no-install-recommends "$@" || exit 75
echo DECK_APT_UNPACK
apt-get -o Acquire::Languages=none install --no-download -y --no-install-recommends "$@" || exit 65
test -s /etc/ssl/certs/ca-certificates.crt || exit 65
rm -f "$ca"
apt-get clean
echo DECK_APT_INSTALLED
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
echo DECK_DEBIAN_OK
