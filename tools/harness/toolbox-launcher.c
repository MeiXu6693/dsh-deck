// Android executes this APK-backed ELF for each toolbox alias. Resolve the
// invoking directory, keeping the alias name even when invoked through PATH.
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/auxv.h>
#include <unistd.h>

int main(int argc, char **argv) {
    const char *invoked = (const char *)getauxval(AT_EXECFN);
    if (!invoked || !*invoked) return 126;
    const char *slash = strrchr(invoked, '/');
    const char *name = slash ? slash + 1 : invoked;
    char parent[PATH_MAX];
    int length = snprintf(parent, sizeof(parent), "%.*s", slash ? (int)(slash - invoked) : 1,
                          slash ? invoked : ".");
    if (length < 0 || (size_t)length >= sizeof(parent)) return 126;
    char dir[PATH_MAX];
    if (!realpath(parent, dir)) { perror(parent); return 126; }

    const char *last = strrchr(dir, '/');
    int alpine = last && strcmp(last + 1, "alpine-bin") == 0;
    char script[PATH_MAX];
    length = alpine ? snprintf(script, sizeof(script), "%s/../deck-alpine-tools.sh", dir)
                    : snprintf(script, sizeof(script), "%s/../cli/%s", dir, name);
    if (length < 0 || (size_t)length >= sizeof(script)) return 126;
    char entry[PATH_MAX];
    if (!realpath(script, entry)) { perror(script); return 126; }

    char **args = calloc((size_t)argc + 3, sizeof(*args));
    if (!args) return 126;
    args[0] = alpine ? "/system/bin/sh" : "node";
    args[1] = entry;
    if (alpine) args[2] = (char *)name;
    memcpy(args + (alpine ? 3 : 2), argv + 1, (size_t)argc * sizeof(*args));
    execvp(args[0], args);
    perror(args[0]);
    return 126;
}
