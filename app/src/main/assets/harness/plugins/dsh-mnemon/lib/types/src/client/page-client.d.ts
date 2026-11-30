import { type JSX, type ReactNode } from 'react';
import type { MemoryJsonValue } from "../core/contracts/index.js";
import type { MnemonSourceManagementClient } from './source-contracts.ts';
export declare function MemorySourcePageFrame(props: {
    locale: string;
    children: ReactNode;
}): JSX.Element;
export declare function createMemorySourcePageClient(management: MnemonSourceManagementClient): {
    canAssist: (operation: string) => boolean;
    assist: <T>(operation: string, input: MemoryJsonValue, confirmed: boolean) => Promise<T>;
    read: <T>(operation: string, input?: MemoryJsonValue, options?: {
        coalesce?: boolean;
    }) => Promise<T>;
    mutate: <T>(operation: string, input: MemoryJsonValue, confirmed: true) => Promise<T>;
};
