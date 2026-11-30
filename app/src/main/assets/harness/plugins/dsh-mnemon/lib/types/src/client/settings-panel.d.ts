import { type JSX } from 'react';
import type { MnemonTranslate } from './locales.ts';
export declare function useScope<S>(scope: {
    getSnapshot(): S;
    subscribe(listener: () => void): () => void;
}): S;
export declare function useStaged<D>(value: D, write: (draft: D) => Promise<void>): {
    draft: D;
    dirty: boolean;
    saving: boolean;
    failed: string | null;
    applied: boolean;
    edit: (next: Partial<D>) => void;
    discard: () => void;
    apply: () => Promise<void>;
};
export declare function useLive<T>(saved: T, write: (value: T) => Promise<void>): {
    value: T;
    failed: string | null;
    set: (value: T) => void;
};
export declare function WriteFailure(props: {
    error: string | null;
    t: MnemonTranslate;
}): JSX.Element | null;
export declare function PanelActions(props: {
    dirty: boolean;
    saving: boolean;
    invalid: string | null;
    failed: string | null;
    applied: boolean;
    disabled: boolean;
    note?: string;
    t: MnemonTranslate;
    onDiscard: () => void;
    onApply: () => void;
}): JSX.Element | null;
