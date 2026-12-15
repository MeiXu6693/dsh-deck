/* Defense in depth for the Deck launcher. The tracer never gains privileges.
 * Run this in the child before loading any guest code or its dependencies. */
#include <linux/filter.h>
#include <linux/landlock.h>
#include <linux/seccomp.h>
#include <stddef.h>
#include <sys/socket.h>
#include <sys/syscall.h>

static int deck_landlock_abi(void) {
    return (int)syscall(SYS_landlock_create_ruleset, NULL, 0, LANDLOCK_CREATE_RULESET_VERSION);
}

/* Keep the read and write grants tied to exactly the same sources used by
 * abwrap. ABI 3 adds TRUNCATE. Older versions cannot enforce that policy. */
static int deck_landlock(const abw_policy_t *policy) {
    if (deck_landlock_abi() < 3) return -1;
    const uint64_t read = LANDLOCK_ACCESS_FS_READ_FILE | LANDLOCK_ACCESS_FS_READ_DIR;
    const uint64_t write = LANDLOCK_ACCESS_FS_WRITE_FILE | LANDLOCK_ACCESS_FS_TRUNCATE |
        LANDLOCK_ACCESS_FS_REMOVE_DIR | LANDLOCK_ACCESS_FS_REMOVE_FILE |
        LANDLOCK_ACCESS_FS_MAKE_DIR | LANDLOCK_ACCESS_FS_MAKE_REG |
        LANDLOCK_ACCESS_FS_MAKE_SOCK | LANDLOCK_ACCESS_FS_MAKE_FIFO |
        LANDLOCK_ACCESS_FS_MAKE_SYM | LANDLOCK_ACCESS_FS_REFER;
    const struct landlock_ruleset_attr rules = {
        .handled_access_fs = read | write | LANDLOCK_ACCESS_FS_EXECUTE |
            LANDLOCK_ACCESS_FS_MAKE_CHAR | LANDLOCK_ACCESS_FS_MAKE_BLOCK,
    };
    int fd = (int)syscall(SYS_landlock_create_ruleset, &rules, sizeof(rules), 0);
    if (fd < 0) return -1;
    int rc = -1;
    for (size_t i = 0; i < policy->rule_count; i++) {
        const abw_rule_t *rule = &policy->rules[i];
        if (rule->shadowed) continue;
        int dir = open(rule->src, O_PATH | O_CLOEXEC | O_NOFOLLOW);
        if (dir < 0) goto done;
        struct stat st;
        if (fstat(dir, &st) || S_ISLNK(st.st_mode)) {
            close(dir);
            goto done;
        }
        uint64_t mask = read;
        if (rule->mode == ABW_MODE_RW) mask |= write;
        if (!S_ISDIR(st.st_mode)) {
            mask &= LANDLOCK_ACCESS_FS_READ_FILE | LANDLOCK_ACCESS_FS_WRITE_FILE |
                    LANDLOCK_ACCESS_FS_TRUNCATE;
            if (S_ISCHR(st.st_mode)) mask |= LANDLOCK_ACCESS_FS_WRITE_FILE;
            if (!strcmp(rule->dst, "/deck/ld-musl")) mask |= LANDLOCK_ACCESS_FS_EXECUTE;
        }
        struct landlock_path_beneath_attr entry = {.allowed_access = mask, .parent_fd = dir};
        int added = (int)syscall(SYS_landlock_add_rule, fd, LANDLOCK_RULE_PATH_BENEATH, &entry, 0);
        close(dir);
        if (added) goto done;
    }
    rc = (int)syscall(SYS_landlock_restrict_self, fd, 0);
done:
    close(fd);
    return rc;
}

/* abwrap's path table does not mediate AF_UNIX connect. A confined command
 * must not connect to the host control or sandbox sockets, even when network
 * access is enabled. socketpair() for local pipes needs no host endpoints. */
static int deck_guard(const abw_policy_t *policy, bool require_landlock, bool allow_bridge) {
    if (prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) ||
        (require_landlock && deck_landlock(policy))) return -1;
    if (allow_bridge) return 0;
    struct sock_filter filter[] = {
        BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, nr)),
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, SYS_socket, 0, 4),
        BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, args[0])),
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, AF_INET, 2, 0),
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, AF_INET6, 1, 0),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ERRNO | EACCES),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),
    };
    struct sock_fprog prog = {.len = sizeof(filter) / sizeof(*filter), .filter = filter};
    return prctl(PR_SET_SECCOMP, SECCOMP_MODE_FILTER, &prog, 0, 0);
}
