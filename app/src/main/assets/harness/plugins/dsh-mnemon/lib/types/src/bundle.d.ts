import type { Context } from '@deepseek-ai/cordis';
declare const groupKey: unique symbol;
declare const init: unique symbol;
export default class MnemonBundle {
    private readonly ctx;
    private readonly config;
    static inject: string[];
    static [groupKey]: boolean;
    constructor(ctx: Context, config: unknown);
    [init](): AsyncGenerator<() => void, void, unknown>;
}
export {};
