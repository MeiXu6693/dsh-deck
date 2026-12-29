"""Private DSH Web mount. Linux FUSE 7.31, arm64. Android owns all grants and file data."""
import base64
import ctypes
import errno
import itertools
import json
import os
import select
import socket
import stat
import sys
from struct import pack, unpack_from

ROOT = '/workspace/storage'
CHUNK = 65536
# linux/fuse.h, enum fuse_opcode
LOOKUP, FORGET, GETATTR, SETATTR = 1, 2, 3, 4
READLINK = 5
MKNOD, MKDIR, UNLINK, RMDIR, RENAME = 8, 9, 10, 11, 12
OPEN, READ, WRITE, STATFS, RELEASE, FSYNC = 14, 15, 16, 17, 18, 20
FLUSH, INIT, OPENDIR, READDIR, RELEASEDIR, FSYNCDIR = range(25, 31)
ACCESS, CREATE, INTERRUPT, DESTROY, BATCH_FORGET, RENAME2 = 34, 35, 36, 38, 42, 45
DIRECT_IO = 1
FALLBACK_ERRORS = frozenset((errno.EACCES, errno.EROFS, errno.ENOENT, errno.ENOSYS,
                             errno.EOPNOTSUPP, errno.EINVAL, errno.EBADF))


def error(code):
    raise OSError(code, os.strerror(code))


class Storage:
    def __init__(self, channel):
        self.channel = channel
        self.sock = None
        self.ids = itertools.count(2)
        self.paths = {1: '/'}
        self.keys = {}
        self.nodes = {}
        self.refs = {}
        self.directories = {}
        self.io_enabled = None

    def close(self):
        if self.sock:
            try:
                self.sock.close()
            finally:
                if hasattr(self, 'reader'):
                    try:
                        self.reader.close()
                    except OSError:
                        pass
                    del self.reader
                self.sock = None

    def exchange(self, data):
        try:
            if not self.sock:
                self.sock = socket.create_connection(('127.0.0.1', self.channel['port']), timeout=10)
                self.sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
                self.sock.sendall(self.channel['authorization'].encode('ascii'))
                self.reader = self.sock.makefile('rb')
            self.sock.sendall(pack('>I', len(data)) + data)
            header = self.reader.read(4)
            if len(header) != 4:
                error(errno.EIO)
            length = int.from_bytes(header, 'big')
            if not 0 < length <= 524288:
                error(errno.EIO)
            response = self.reader.read(length)
            if len(response) != length:
                error(errno.EIO)
            return response
        except (OSError, ValueError):
            self.close()
            error(errno.EIO)  # Never replay an uncertain mutation.

    def request(self, op, path, **fields):
        data = json.dumps(dict(op=op, path=path, **fields), ensure_ascii=False).encode()
        raw = self.exchange(data)
        try:
            response = json.loads(raw)
        except ValueError:
            self.close()
            error(errno.EIO)
        if 'error' in response:
            error(response['error'])
        return response

    def transfer(self, op, handle, offset, size, data=b''):
        raw = self.exchange(pack('<BQQI', op, handle, offset, size) + data)
        if len(raw) < 8:
            error(errno.EIO)
        err, count = unpack_from('<iI', raw)
        if err:
            error(err)
        if count > size or (op == 2 and len(raw) != 8):
            error(errno.EIO)
        if op == 1:
            if len(raw) != 8 + count:
                error(errno.EIO)
            return raw[8:]
        return count

    def io_supported(self):
        if self.io_enabled is None:
            try:
                self.io_enabled = bool(self.request('capabilities', '/').get('io'))
            except OSError as exc:
                if exc.errno in FALLBACK_ERRORS:
                    self.io_enabled = False
                else:
                    raise
        return self.io_enabled

    def attr(self, node, info):
        mode = (stat.S_IFDIR | 0o555) if info['dir'] else (stat.S_IFREG | 0o444)
        if info.get('write'):
            mode |= 0o222
        size, t = info.get('size', 0), info.get('time', 0)
        return pack('<6Q10I', node, size, (size + 511) // 512, t, t, t,
                    0, 0, 0, mode, 2 if info['dir'] else 1, 0, 0, 0, 4096, 0)

    def entry(self, path, info):
        key = info.get('ino')
        node = self.nodes.get((path, key))
        if node is None:
            node = next(self.ids)
            self.paths[node], self.keys[node] = path, key
            self.nodes[path, key] = node
        self.refs[node] = self.refs.get(node, 0) + 1
        # Reuse only directory names during a walk. File names and all attributes
        # stay uncached. The helper revalidates the path and grants on every operation.
        entry_ns = 250_000_000 if info['dir'] and key is not None else 0
        return pack('<4Q2I', node, 1, 0, 0, entry_ns, 0) + self.attr(node, info)

    def forget(self, node, n):
        if node in self.refs:
            self.refs[node] -= n
            if self.refs[node] <= 0:
                index = (self.paths[node], self.keys[node])
                if self.nodes.get(index) == node:
                    del self.nodes[index]
                del self.refs[node], self.paths[node], self.keys[node]

    def handle(self, op, node, body):
        if op == INIT:
            return pack('<IIIIHHIIHHI7I', 7, 31, 0, 1 << 5, 0, 0, CHUNK, 1, 0, 0, 0, *([0]*7))
        if op == FORGET:
            self.forget(node, unpack_from('<Q', body)[0])
            return None
        if op == BATCH_FORGET:
            for pos in range(8, len(body), 16):
                self.forget(*unpack_from('<QQ', body, pos))
            return None
        if op == INTERRUPT:
            error(errno.EAGAIN)
        if op == RELEASE:
            if self.io_enabled is True:
                fh = unpack_from('<Q', body)[0]
                try:
                    self.request('release', '/', handle=fh)
                except OSError:
                    pass
            return b''
        if op in (FLUSH, FSYNCDIR, DESTROY):
            return b''
        if op == RELEASEDIR:
            handle = self.directories.pop(unpack_from('<Q', body)[0], None)
            if handle:
                self.request('closedir', '/', handle=handle)
            return b''
        if op == STATFS:
            return pack('<5Q10I', 0, 0, 0, 0, 0, 4096, 255, 4096, *([0]*7))
        if op in (READ, WRITE) and self.io_enabled is True:
            fh, off, size = unpack_from('<QQI', body)
            if op == READ:
                return self.transfer(1, fh, off, min(CHUNK, size))
            return pack('<II', self.transfer(2, fh, off, size, body[40:40+size]), 0)
        path = self.paths.get(node)
        if not path:
            error(errno.ESTALE)
        key = self.keys.get(node)
        if op == READLINK:
            # Only directories and regular files are exposed. Appine returns the daemon's
            # error directly from readlinkat, so ENOSYS would break realpath on this mount;
            # Linux answers readlink on a non-symlink with EINVAL.
            error(errno.EINVAL)
        if op in (LOOKUP, MKDIR, CREATE, MKNOD, RMDIR, UNLINK):
            skip = {MKDIR: 8, MKNOD: 16, CREATE: 16}.get(op, 0)
            child = os.path.join(path, body[skip:].split(b'\0')[0].decode())
            if op in (UNLINK, RMDIR):
                meta = self.request('stat', child)
                self.request('unlink' if op == UNLINK else 'rmdir', child, ino=meta.get('ino'))
                return b''
            if op == MKNOD and not stat.S_ISREG(unpack_from('<I', body)[0]):
                error(errno.EPERM)
            if op == CREATE and self.io_supported():
                flags = unpack_from('<I', body)[0]
                answer = self.request('open', child, flags=flags, create=True)
                handle = answer.pop('handle')
                return self.entry(child, answer) + pack('<QII', handle, DIRECT_IO, 0)
            kind = {LOOKUP: 'stat', MKDIR: 'mkdir'}.get(op, 'create')
            result = self.entry(child, self.request(kind, child))
            return result + (pack('<QII', 0, DIRECT_IO, 0) if op == CREATE else b'')
        if op == OPENDIR:
            fh = next(self.ids)
            fields = {} if key is None else {'ino': key}
            self.directories[fh] = self.request('opendir', path, **fields)['handle']
            return pack('<QII', fh, 0, 0)
        if op == OPEN:
            flags = unpack_from('<I', body)[0]
            if self.io_supported():
                answer = self.request('open', path, ino=key, flags=flags)
                return pack('<QII', answer['handle'], DIRECT_IO, 0)
            info = self.request('stat', path)
            if key != info.get('ino'):
                error(errno.ESTALE)
            if flags & os.O_ACCMODE and not info.get('write'):
                error(errno.EROFS)
            return pack('<QII', 0, DIRECT_IO, 0)
        if op == SETATTR:
            valid = unpack_from('<I', body)[0]
            if not valid & 8 or valid & 7:
                error(errno.EOPNOTSUPP)
            if key is None:
                error(errno.EROFS)
            # The helper checks the inode before truncating and returns fstat on
            # the pinned descriptor. Older helpers need a separate final stat.
            info = self.request('truncate', path, ino=key, offset=unpack_from('<Q', body, 16)[0])
            if 'ino' not in info:
                info = self.request('stat', path)
            if info.get('ino') != key:
                error(errno.ESTALE)
            return bytes(16) + self.attr(node, info)
        if op in (GETATTR, ACCESS):
            info = {'dir': True} if node == 1 and op == GETATTR else self.request('stat', path)
            if key != info.get('ino') and node != 1:
                error(errno.ESTALE)
            if op == ACCESS:
                flags = unpack_from('<I', body)[0]
                if flags & os.W_OK and not info.get('write'):
                    error(errno.EROFS)
                return b''
            return bytes(16) + self.attr(node, info)
        if op == READDIR:
            fh, off, size = unpack_from('<QQI', body)
            handle = self.directories.get(fh)
            if handle is None:
                error(errno.ESTALE)
            limit = min(size, CHUNK)
            page = self.request('readdir', path, handle=handle, offset=off, size=limit)
            records = base64.b64decode(page['data'], validate=True)
            if len(records) > limit:
                error(errno.EIO)
            return records
        if op in (READ, WRITE):
            _, off, size = unpack_from('<QQI', body)
            if op == READ:
                answer = self.request('read', path, ino=key, offset=off, size=min(CHUNK, size))
                return base64.b64decode(answer['data'])
            answer = self.request('write', path, ino=key, offset=off,
                                  data=base64.b64encode(body[40:40+size]).decode())
            return pack('<II', answer['count'], 0)
        if op == FSYNC:
            # Legacy helpers still need the path and inode.
            fields = {'handle': unpack_from('<Q', body)[0]} if self.io_enabled else {}
            self.request('sync', path, ino=key, **fields)
            return b''
        if op in (RENAME, RENAME2):
            parent = unpack_from('<Q', body)[0]
            if op == RENAME2 and unpack_from('<I', body, 8)[0]:
                error(errno.EOPNOTSUPP)
            src, dst = body[16 if op == RENAME2 else 8:].split(b'\0')[:2]
            old = os.path.join(path, src.decode())
            new = os.path.join(self.paths[parent], dst.decode())
            meta = self.request('stat', old)
            self.request('rename', old, ino=meta.get('ino'), to=new)
            for i, p in self.paths.items():
                if p == old or p.startswith(old + '/'):
                    self.nodes.pop((p, self.keys[i]), None)
                    self.paths[i] = new + p[len(old):]
                    self.nodes[self.paths[i], self.keys[i]] = i
            return b''
        error(errno.ENOSYS)


def serve(fd, storage):
    while True:
        ready, _, _ = select.select([fd, 0], [], [])
        if 0 in ready:
            return
        msg = os.read(fd, 2 * CHUNK)
        _, op, unique, node = unpack_from('<IIQQ', msg)
        try:
            payload = storage.handle(op, node, msg[40:])
            if payload is None:
                continue
            code = 0
        except OSError as exc:
            code, payload = -(exc.errno or errno.EIO), b''
        except Exception:
            code, payload = -errno.EIO, b''
        try:
            os.write(fd, pack('<IiQ', 16+len(payload), code, unique) + payload)
        except FileNotFoundError:
            pass  # interrupted request
        if op == DESTROY:
            return


def main():
    storage = Storage(json.loads(sys.stdin.buffer.readline(512)))
    fd = os.open('/dev/fuse', os.O_RDWR)
    created = not os.path.lexists(ROOT)
    if not created:
        if os.path.islink(ROOT) or os.path.ismount(ROOT):
            error(errno.EBUSY)
        with os.scandir(ROOT) as entries:
            if next(entries, None) is not None:
                error(errno.EBUSY)
    else:
        os.mkdir(ROOT, 0o500)
    libc = ctypes.CDLL(None, use_errno=True)
    target = os.fsencode(ROOT)
    options = f'fd={fd},rootmode=40000,user_id={os.getuid()},group_id={os.getgid()},max_read={CHUNK}'
    if libc.mount(b'deck', target, b'fuse', 2 | 4 | 8, options.encode()):
        code = ctypes.get_errno()
        if created:
            os.rmdir(ROOT)
        error(code)
    # Leave a failed connection inaccessible on unexpected exit.
    serve(fd, storage)
    os.close(fd)
    if libc.umount2(target, 2) == 0 and created:
        os.rmdir(ROOT)


if __name__ == '__main__':
    main()
