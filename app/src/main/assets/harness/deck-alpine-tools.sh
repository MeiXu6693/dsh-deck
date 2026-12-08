# Invoked by an APK-backed toolbox alias, with one argument per original word.
set -eu
tool=$1
shift
if [ "$tool" != alpine ]; then
    set -- "$tool" "$@"
elif [ "$#" = 0 ]; then
    set -- /bin/sh
fi
workspace=${DECK_ALPINE_WORKSPACE:?}
cwd=$(pwd -P)
case "$cwd" in
    "$workspace"|"$workspace"/*) ;;
    *) echo "Alpine tools require a working directory in the current workspace" >&2; exit 1 ;;
esac
native=${DECK_ALPINE_NATIVE:?}
rootfs=${DECK_ALPINE_ROOTFS:?}
tmp=${TMPDIR:?}
export LD_LIBRARY_PATH=$native
export PROOT_LOADER=$native/libproot_loader.so PROOT_TMP_DIR=$tmp

# Keep host and /workspace spellings valid for arguments and subprocesses.
# Remove Android-only interpreter settings in the guest, after PRoot has loaded.
set -- -w "$cwd" /bin/sh -c '
    unset LD_LIBRARY_PATH PYTHONHOME PYTHONPATH NODE_OPTIONS NODE_EXTRA_CA_CERTS npm_config_script_shell
    unset PROOT_LOADER PROOT_TMP_DIR DECK_TERMINAL_BASH
    export PATH="$DECK_ALPINE_PATH" HOME="$DECK_ALPINE_WORKSPACE" TMPDIR=/tmp TMP=/tmp TEMP=/tmp SHELL=/bin/sh
    exec "$@"
' sh "$@"
set -- -b "$workspace:$workspace" -b "$workspace:/workspace" -b "$tmp:$tmp" -b "$tmp:/tmp" "$@"
for device in /dev/null /dev/zero /dev/random /dev/urandom /dev/tty /dev/ptmx /dev/pts /proc /sys; do
    if [ -e "$device" ]; then set -- -b "$device" "$@"; fi
done
# Keep a shell parent for deckrun. In an interactive terminal the command can
# be the foreground process group leader, which cannot call setsid itself.
status=0
"$native/libdeckrun.so" --net "${DECK_ALPINE_NETWORK:?}" -- "$native/libproot.so" \
    --kill-on-exit --link2symlink -0 -r "$rootfs" "$@" || status=$?
exit "$status"
