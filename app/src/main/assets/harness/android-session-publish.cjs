const fs = require('node:fs/promises');
const { syncBuiltinESMExports } = require('node:module');

const link = fs.link;
const dshHome = process.env.DSH_HOME || '/opt/deck-dsh-home';
const sessionLog = /^\/(?:workspace\/\.dsh|opt\/deck-dsh-home)\/sessions\/[^/]+\/[^/]+\/session(?:\.v[0-9]+)?\.jsonl(?:\.zstd)?$/;

// DSH holds the session's write lease and fsyncs the staged file before this
// call. Android's hard-link policy and PRoot's emulation cannot publish that
// file reliably. Rename in the same directory preserves the atomic publish;
// DSH already accepts an absent temp file during cleanup.
fs.link = async (source, target) => {
    if (typeof source !== 'string' || typeof target !== 'string' ||
        !(sessionLog.test(target) || (target.startsWith(dshHome + '/') &&
          sessionLog.test('/opt/deck-dsh-home' + target.slice(dshHome.length)))) || !source.startsWith(target) ||
        !/^\.[0-9a-f]{12}\.tmp$/.test(source.slice(target.length))) {
        return link(source, target);
    }
    try {
        await fs.lstat(target);
    } catch (error) {
        if (error.code !== 'ENOENT') throw error;
        await fs.rename(source, target);
        return;
    }
    const error = new Error('Harness session artifact already exists');
    error.code = 'EEXIST';
    throw error;
};
syncBuiltinESMExports();

// ── PRoot 内嵌 spawn 守卫 ──────────────────────────────────────────────
// Android 上 DSH 宿主跑在 PRoot 里：tracee 一旦 fork/exec，PRoot 会把整个 tracee
// 收掉，node/libproot/libdeckrun 一起消失（实测退出码常为 0，界面上就是「DSH
// host 已退出（code=0）」）。这里拦住宿主进程里的 child_process：
//   DECK_NESTED_SPAWN=observe（默认）只记录，行为不变；
//   DECK_NESTED_SPAWN=block  直接抛错，把「宿主被打死」降级成「该工具报错」；
//   DECK_NESTED_SPAWN=allow  整个关掉。
// 记录写到 DECK_SPAWN_LOG（默认 /opt/deck-dsh-home/logs/nested-spawn.log），一分钟
// 最多 20 行；目录不可写时退回 stderr。
const spawnMode = (process.env.DECK_NESTED_SPAWN || 'observe').toLowerCase();
const spawnLogPath = process.env.DECK_SPAWN_LOG || dshHome + '/logs/nested-spawn.log';
let spawnLogWindow = 0;
let spawnLogLines = 0;

function describeSpawn(args) {
    const first = args.length > 0 ? args[0] : undefined;
    const rest = args.length > 1 ? args[1] : undefined;
    if (typeof first === 'string' && Array.isArray(rest)) return [first, ...rest].join(' ');
    if (Array.isArray(first)) return first.join(' ');
    return String(first === undefined ? '' : first);
}

function recordSpawn(name, args) {
    const now = Date.now();
    if (now - spawnLogWindow > 60_000) {
        spawnLogWindow = now;
        spawnLogLines = 0;
    }
    if (spawnLogLines >= 20) return;
    spawnLogLines += 1;
    const line = new Date(now).toISOString() + ' ' + name + ' ' + describeSpawn(args).slice(0, 300) + '\n';
    try {
        require('node:fs').mkdirSync(require('node:path').dirname(spawnLogPath), { recursive: true });
        require('node:fs').appendFileSync(spawnLogPath, line);
    } catch {
        process.stderr.write('[deck-spawn-guard] ' + line);
    }
}

if (spawnMode !== 'allow') {
    const childProcess = require('node:child_process');
    for (const name of ['spawn', 'exec', 'execFile', 'spawnSync', 'execSync', 'execFileSync']) {
        const original = childProcess[name];
        if (typeof original !== 'function') continue;
        childProcess[name] = function (...args) {
            recordSpawn(name, args);
            if (spawnMode === 'block') {
                const error = new Error(
                    'DECK_NESTED_SPAWN_BLOCKED: ' + name +
                    ' 在 PRoot 里会直接杀掉 DSH 宿主；请改用 bash 工具（已桥接到 Android 沙箱）执行。',
                );
                error.code = 'DECK_NESTED_SPAWN_BLOCKED';
                throw error;
            }
            return original.apply(this, args);
        };
    }
    // ESM 的具名导入绑定在 CJS 命名空间上；不同步的话 import { spawn } 拿到的仍是原函数。
    syncBuiltinESMExports();
}
