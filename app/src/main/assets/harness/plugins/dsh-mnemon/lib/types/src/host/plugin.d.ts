import { LiveConfig, type LiveHostConfig } from './config/live.ts';
import type { Config as MnemonConfig } from './protocol.ts';
export declare const name = "dsh-mnemon";
export declare const provide: string[];
export declare const inject: string[];
export { LiveConfig as Config };
export type { MnemonConfig };
export declare function apply(rawContext: unknown, rawConfig?: MnemonConfig | LiveHostConfig): void;
