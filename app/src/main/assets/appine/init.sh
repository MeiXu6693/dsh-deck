#!/bin/sh
# $1 is the versioned Alpine HTTPS repository, remaining arguments are package constraints.
set -eu
repo=$1
shift
case "$repo" in https://*) ;; *) exit 64 ;; esac
[ "$#" -gt 0 ] || exit 64
mkdir -p /etc/target /etc/profile.d /opt/deck-config /opt/deck-dsh-home /workspace /tmp /root /run
chmod 1777 /tmp
. /opt/deck/mirrors.sh
cp /opt/deck/mirrors.sh /etc/profile.d/99-deck-mirrors.sh
chmod 644 /etc/profile.d/99-deck-mirrors.sh
printf '%s/main\n%s/community\n' "$repo" "$repo" > /etc/apk/repositories
# Keep Alpine's default TLS verification and apk trusted signing keys.
echo DECK_APK_START
/sbin/apk add --no-cache --no-progress "$@" || exit 65
echo DECK_APK_INSTALLED
for tool in node bash git gh rg python3 tar timeout curl jq; do
    command -v "$tool" >/dev/null || exit 66
done
for tool in npm npx pnpm dsh; do
    if command -v "$tool" >/dev/null; then exit 67; fi
done
python3 -B -c 'import PIL, pypdf' || exit 68
echo DECK_ALPINE_OK
