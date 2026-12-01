// Each host's bin/<command> links to this APK executable. The matching
// cli/<command> links to the JS entry declared by the packaged tool.
#include <errno.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/auxv.h>
#include <unistd.h>

int main(int argc, char **argv) {
    const char *invoked = (const char *)getauxval(AT_EXECFN);
    const char *slash = invoked ? strrchr(invoked, '/') : NULL;
    const char *name = slash ? slash + 1 : invoked;
    if (!name || !*name) return 126;

    char cli[PATH_MAX];
    int dir_length = slash ? (int)(slash - invoked) : 1;
    int length = snprintf(cli, sizeof(cli), "%.*s/../cli/%s",
                          dir_length, slash ? invoked : ".", name);
    if (length < 0 || (size_t)length >= sizeof(cli)) return 126;

    // Pass the canonical filename so Node resolves the package's own modules.
    char entry[PATH_MAX];
    if (!realpath(cli, entry)) {
        perror(cli);
        return 126;
    }
    char **args = calloc((size_t)argc + 2, sizeof(*args));
    if (!args) return 126;
    args[0] = "node";
    args[1] = entry;
    memcpy(args + 2, argv + 1, (size_t)argc * sizeof(*args));
    execvp(args[0], args);
    perror("launching packaged CLI with node");
    return 126;
}
