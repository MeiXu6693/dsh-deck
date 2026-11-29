import { type Volatile } from '@deepseek-ai/cosmokit';
import z from '@deepseek-ai/schemastery';
import type { Config } from '../protocol.ts';
export type LiveHostConfig = {
    [Key in keyof Config]-?: Key extends 'remoteAccess' ? Config[Key] : Volatile<Config[Key]>;
};
export declare function plainHostConfig(value?: unknown): Config;
export declare const LiveConfig: z<Config, LiveHostConfig>;
