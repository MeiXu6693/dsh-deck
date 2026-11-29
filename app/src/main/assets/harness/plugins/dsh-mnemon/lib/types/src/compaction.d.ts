import { BasicCompactionEngine } from '@deepseek-ai/dsh-compaction-basic';
export default class MnemonCompactionEngine extends BasicCompactionEngine {
    constructor(...[ctx, config]: ConstructorParameters<typeof BasicCompactionEngine>);
    protected summarize(...[input, agent, signal]: Parameters<BasicCompactionEngine['summarize']>): ReturnType<BasicCompactionEngine['summarize']>;
}
