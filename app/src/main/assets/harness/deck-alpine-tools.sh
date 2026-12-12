# Invoked by an APK-backed toolbox alias, with one argument per original word.
#
# The DSH host spawns CLI plugins on its own PATH (the code review page runs
# forge's `gh` / `glab` that way). Android cannot execve an Alpine ELF kept in
# app data, so this shim re-enters the same abwrap view the agent's bash uses:
# libdeckrun + libabwrap + /deck/ld-musl, no second PRoot world. Every path and
# the network/DNS facts arrive through DECK_ALPINE_* from the host environment.
set -eu
tool=$1
shift
if [ "$tool" = alpine ]; then
    [ "$#" -gt 0 ] || set -- /bin/sh
else
    set -- "$tool" "$@"
fi
workspace=${DECK_ALPINE_WORKSPACE:?}
native=${DECK_ALPINE_NATIVE:?}
rootfs=${DECK_ALPINE_ROOTFS:?}
state=${DECK_ALPINE_STATE:?}
gh=${DECK_ALPINE_GH_DIR:?}
network=${DECK_ALPINE_NETWORK:?}
dns=${DECK_ALPINE_DNS:-}
tz=${DECK_ALPINE_TZ:-UTC}

mkdir -p "$state"
run=$state/run-$$
rm -rf "$run"
mkdir -p "$run"
mkdir -p "$run/tmp"
resolv=$run/resolv.conf
: > "$resolv"
for server in $dns; do
    echo "nameserver $server" >> "$resolv"
done

# A host process may start anywhere: the DSH host serves several sessions, so
# the caller's directory can be any workspace under the work root. Bind that one
# and chdir there; anything else falls back to the configured workspace.
root=${DECK_ALPINE_ROOT:-$workspace}
cwd=$(pwd -P 2>/dev/null || printf '%s' "$workspace")
case "$cwd" in
    "$workspace"|"$workspace"/*) ;;
    "$root"/*) ;;
    *) cwd=$workspace ;;
esac

# The guest gets a fixed environment: the host's own LD_LIBRARY_PATH/NODE_* do
# not belong to musl and the tool should not see the host's credentials.
set -- /usr/bin/env -i \
    PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
    HOME="$workspace" TMPDIR=/tmp TMP=/tmp TEMP=/tmp LANG=C.UTF-8 TERM=dumb TZ="$tz" GH_CONFIG_DIR=/deck/gh \
    "$@"
set -- /deck/ld-musl --argv0=env "$@"
set -- -- "$@"
set -- --chdir "$cwd" "$@"
set -- --ro-bind "$resolv" /etc/resolv.conf "$@"
set -- --bind "$workspace" "$workspace" "$@"
if [ "$cwd" != "$workspace" ]; then set -- --bind "$cwd" "$cwd" "$@"; fi
# Read-only: the host-spawned tools only read the credentials the terminal wrote.
set -- --ro-bind "$gh" /deck/gh "$@"
for name in bin sbin lib usr etc var; do
    if [ -e "$rootfs/$name" ]; then set -- --ro-bind "$rootfs/$name" "/$name" "$@"; fi
done
set -- --ro-bind "$native/libdeckmusl.so" /deck/ld-musl --proc /proc --tmpfs /tmp "$@"
for device in /dev/null /dev/zero /dev/urandom /dev/random /dev/tty; do
    if [ -e "$device" ]; then set -- --ro-bind "$device" "$device" "$@"; fi
done

# abwrap options, prepended in reverse so the final order matches AlpineRunner.
set -- --die-with-parent "$@"
set -- --quiet "$@"
set -- --log stderr "$@"
set -- --state-dir "$run" "$@"
set -- --backend seccomp "$@"
for key in DECK_MUSL_MODE DECK_REQUIRE_LANDLOCK DECK_LOCAL_BRIDGE LD_LIBRARY_PATH LD_PRELOAD \
    PROOT_LOADER PROOT_TMP_DIR NODE_OPTIONS NODE_EXTRA_CA_CERTS PYTHONHOME PYTHONPATH; do
    set -- --unsetenv "$key" "$@"
done
# libabwrap enables the musl exec handling (guest->guest execve) only when this
# is set in *its* environment; the guest gets it unset below. Without it, exec'ing
# gh from env fails with EACCES under Landlock.
export DECK_MUSL_MODE=1
set -- "$native/libabwrap.so" "$@"

# deckrun options, again prepended in reverse.
set -- -- "$@"
set -- --max-file-mb 512 "$@"
set -- --max-procs 512 "$@"
set -- --nice 10 "$@"
set -- --net "$network" "$@"
status=0
"$native/libdeckrun.so" "$@" || status=$?
rm -rf "$run"
exit "$status"
