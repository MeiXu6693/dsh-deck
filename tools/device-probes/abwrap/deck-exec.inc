/*
 * Android cannot execve an Alpine ELF in the private data directory. Run
 * musl from the installed APK, then let it open the virtual executable under
 * exactly the same path policy. Never give the guest a host filesystem path.
 * This is included by the pinned arm64 abwrap tracer.
 */
#define DECK_LD "/deck/ld-musl"
#define DECK_MAX_ARGS 4096

static int deck_executable(const abw_policy_t *policy, const char *path,
                           char header[256]) {
    abw_resolved_path_t file;
    int rc = abw_policy_resolve(policy, path, true, false, &file);
    if (rc) return rc;
    struct stat st;
    if (lstat(file.host_path, &st)) return -errno;
    if (!S_ISREG(st.st_mode) || !(st.st_mode & S_IXUSR)) return -EACCES;
    int fd = open(file.host_path, O_RDONLY | O_CLOEXEC | O_NONBLOCK | O_NOFOLLOW);
    if (fd < 0) return -errno;
    ssize_t n = read(fd, header, 255);
    rc = n < 0 ? -errno : 0;
    close(fd);
    if (rc) return rc;
    if (n < 2) return -ENOEXEC;
    header[n] = '\0';
    return 0;
}

static int deck_push(pid_t pid, uintptr_t *cursor, const char *s, uintptr_t *ptr) {
    size_t len = strlen(s) + 1;
    *cursor = (*cursor - len) & ~(uintptr_t)15;
    *ptr = *cursor;
    return abw_remote_write(pid, *cursor, s, len);
}

static int deck_exec(pid_t pid, abw_regs_t *r, const abw_policy_t *policy, bool *dirty) {
    char raw[PATH_MAX], path[PATH_MAX];
    int rc = abw_remote_read_string(pid, regs_arg(r, 0), raw);
    if (rc) return rc;
    rc = virtual_path_from_arg(pid, AT_FDCWD, raw, policy, path);
    if (rc) return rc;

    abw_resolved_path_t loader;
    rc = abw_policy_resolve(policy, DECK_LD, true, false, &loader);
    if (rc || loader.mode != ABW_MODE_RO) return -EACCES;
    if (!strcmp(path, DECK_LD)) {
        *dirty = true;
        return write_scratch_path(pid, r, 0, 0, loader.host_path);
    }

    char header[256], interp[256], opt[256] = "";
    rc = deck_executable(policy, path, header);
    if (rc) return rc;
    bool script = header[0] == '#' && header[1] == '!';
    if (script) {
        char *eol = strpbrk(header, "\r\n");
        if (!eol) return -ENOEXEC;
        *eol = '\0';
        char *p = header + 2;
        p += strspn(p, " \t");
        if (*p != '/') return -ENOEXEC;
        size_t n = strcspn(p, " \t");
        memcpy(interp, p, n);
        interp[n] = '\0';
        p += n;
        p += strspn(p, " \t");
        strcpy(opt, p);
        rc = deck_executable(policy, interp, header);
        if (rc) return rc;
    }
    if (memcmp(header, ELFMAG, SELFMAG) != 0) return -ENOEXEC;

    /* Reuse caller strings, but not its vector. Keep the number of arguments
     * stripped by ld-musl even for AArch64's 16-byte SP alignment (Go/gh). */
    uintptr_t av[DECK_MAX_ARGS + 8], old = regs_arg(r, 1);
    uintptr_t cursor = regs_sp(r) - 256;
    uintptr_t arg0 = 0, loader_arg;
    if (old && (rc = abw_remote_read(pid, old, &arg0, sizeof(arg0)))) return rc;
    rc = deck_push(pid, &cursor, loader.host_path, &loader_arg);
    if (rc) return rc;
    size_t argc = 0;
#define DECK_ARG(s) do { rc = deck_push(pid, &cursor, s, &av[argc++]); if (rc) return rc; } while (0)
    DECK_ARG(DECK_LD);
    if (!script && arg0) {
        DECK_ARG("--argv0");
        av[argc++] = arg0;
    }
    DECK_ARG("--");
    if (script) {
        DECK_ARG(interp);
        if (opt[0]) DECK_ARG(opt);
    }
    DECK_ARG(path);
#undef DECK_ARG
    if (arg0) {
        for (size_t i = 1; ; i++) {
            if (i >= DECK_MAX_ARGS) return -E2BIG;
            uintptr_t arg;
            rc = abw_remote_read(pid, old + i * sizeof(arg), &arg, sizeof(arg));
            if (rc) return rc;
            if (!arg) break;
            av[argc++] = arg;
        }
    }
    av[argc++] = 0;
    cursor = (cursor - argc * sizeof(*av)) & ~(uintptr_t)15;
    rc = abw_remote_write(pid, cursor, av, argc * sizeof(*av));
    if (rc) return rc;
    regs_set_arg(r, 0, loader_arg);
    regs_set_arg(r, 1, cursor);
    *dirty = true;
    return 0;
}
