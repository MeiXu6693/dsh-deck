/* Minimal N-API flock binding for Android (bionic).
 * DSH's @deepseek-ai/node-addon-system only ships linux/darwin binaries and its
 * JS guard rejects process.platform === 'android'. This binding implements the
 * same contract the official addon exposes: tryLock(fd, callback) performs one
 * nonblocking LOCK_EX in async work and reports 0 or -errno to the callback.
 * The addon itself is platform-neutral C + flock(2); only bionic needs the build.
 */
#include <node_api.h>
#include <errno.h>
#include <fcntl.h>
#include <stdlib.h>
#include <sys/file.h>
#include <sys/syscall.h>
#include <unistd.h>

#ifndef __NR_renameat2
#define __NR_renameat2 382
#endif
#ifndef RENAME_NOREPLACE
#define RENAME_NOREPLACE (1 << 0)
#endif

typedef struct {
  napi_async_work work;
  napi_ref callback;
  int fd;
  int error;
} LockTask;

static void ExecuteLock(napi_env env, void* data) {
  LockTask* task = (LockTask*)data;
  task->error = flock(task->fd, LOCK_EX | LOCK_NB) == 0 ? 0 : -errno;
}

static void CompleteLock(napi_env env, napi_status status, void* data) {
  LockTask* task = (LockTask*)data;
  napi_handle_scope scope;
  napi_open_handle_scope(env, &scope);
  napi_value callback = NULL;
  napi_value global = NULL;
  napi_value argument = NULL;
  napi_value undefined = NULL;
  if (napi_get_reference_value(env, task->callback, &callback) == napi_ok &&
      napi_get_global(env, &global) == napi_ok &&
      napi_create_int32(env, task->error, &argument) == napi_ok &&
      napi_get_undefined(env, &undefined) == napi_ok) {
    napi_value ignored = NULL;
    napi_call_function(env, global, callback, 1, &argument, &ignored);
  }
  napi_delete_reference(env, task->callback);
  napi_delete_async_work(env, task->work);
  napi_close_handle_scope(env, scope);
  free(task);
}

static napi_value TryLock(napi_env env, napi_callback_info info) {
  size_t argc = 2;
  napi_value argv[2] = { NULL, NULL };
  napi_get_cb_info(env, info, &argc, argv, NULL, NULL);
  int32_t fd = -1;
  napi_valuetype type = napi_undefined;
  if (argc < 2 || napi_get_value_int32(env, argv[0], &fd) != napi_ok || fd < 0 ||
      napi_typeof(env, argv[1], &type) != napi_ok || type != napi_function) {
    napi_throw_type_error(env, NULL, "tryLock(fd, callback) requires an open descriptor and a callback");
    return NULL;
  }
  LockTask* task = (LockTask*)calloc(1, sizeof(LockTask));
  if (task == NULL) {
    napi_throw_error(env, NULL, "out of memory");
    return NULL;
  }
  task->fd = fd;
  napi_value name = NULL;
  napi_value resource = NULL;
  napi_value undefined = NULL;
  if (napi_create_reference(env, argv[1], 1, &task->callback) != napi_ok ||
      napi_create_string_utf8(env, "deck-flock", NAPI_AUTO_LENGTH, &name) != napi_ok ||
      napi_create_object(env, &resource) != napi_ok ||
      napi_create_async_work(env, resource, name, ExecuteLock, CompleteLock, task, &task->work) != napi_ok ||
      napi_queue_async_work(env, task->work) != napi_ok) {
    napi_throw_error(env, NULL, "failed to queue flock work");
    return NULL;
  }
  napi_get_undefined(env, &undefined);
  return undefined;
}

/* Atomically publish src as dst without replacing an existing dst.
 * Android SELinux denies link(2) in app data, so the JSONL session store cannot use its
 * upstream hard-link publish. renameat2(RENAME_NOREPLACE) keeps both guarantees: dst
 * becomes visible only as the complete file, and an existing dst is never overwritten.
 * Returns 0 on success or -errno (EEXIST when dst already exists). */
static napi_value RenameNoReplace(napi_env env, napi_callback_info info) {
  size_t argc = 2;
  napi_value argv[2] = { NULL, NULL };
  char src[4096];
  char dst[4096];
  size_t length = 0;
  if (argc < 2 || napi_get_cb_info(env, info, &argc, argv, NULL, NULL) != napi_ok ||
      napi_get_value_string_utf8(env, argv[0], src, sizeof(src), &length) != napi_ok ||
      napi_get_value_string_utf8(env, argv[1], dst, sizeof(dst), &length) != napi_ok) {
    napi_throw_type_error(env, NULL, "renameNoReplace(src, dst) requires two paths");
    return NULL;
  }
  int rc = (int)syscall(__NR_renameat2, AT_FDCWD, src, AT_FDCWD, dst, RENAME_NOREPLACE);
  if (rc != 0) rc = -errno;
  napi_value out = NULL;
  napi_create_int32(env, rc, &out);
  return out;
}

NAPI_MODULE_INIT() {
  napi_value fn = NULL;
  if (napi_create_function(env, "tryLock", NAPI_AUTO_LENGTH, TryLock, NULL, &fn) == napi_ok) {
    napi_set_named_property(env, exports, "tryLock", fn);
  }
  napi_value renameFn = NULL;
  if (napi_create_function(env, "renameNoReplace", NAPI_AUTO_LENGTH, RenameNoReplace, NULL, &renameFn) == napi_ok) {
    napi_set_named_property(env, exports, "renameNoReplace", renameFn);
  }
  return exports;
}
