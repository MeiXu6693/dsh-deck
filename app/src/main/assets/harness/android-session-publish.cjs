const fs = require('node:fs/promises');
const { syncBuiltinESMExports } = require('node:module');

const link = fs.link;
const sessionLog = /^\/(?:workspace\/\.dsh|opt\/mika-dsh-home)\/sessions\/[^/]+\/[^/]+\/session(?:\.v[0-9]+)?\.jsonl(?:\.zstd)?$/;

// DSH holds the session's write lease and fsyncs the staged file before this
// call. Android's hard-link policy and PRoot's emulation cannot publish that
// file reliably. Rename in the same directory preserves the atomic publish;
// DSH already accepts an absent temp file during cleanup.
fs.link = async (source, target) => {
    if (typeof source !== 'string' || typeof target !== 'string' ||
        !sessionLog.test(target) || !source.startsWith(target) ||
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
