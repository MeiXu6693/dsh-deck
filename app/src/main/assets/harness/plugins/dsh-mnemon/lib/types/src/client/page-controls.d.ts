import { type InputHTMLAttributes, type JSX } from 'react';
import type { MnemonTranslate } from './locales.ts';
export declare function SearchField({ label, className, ...input }: {
    label: string;
    className?: string | undefined;
} & InputHTMLAttributes<HTMLInputElement>): JSX.Element;
export interface FieldOption<T extends string> {
    value: T;
    label: string;
    detail?: string | undefined;
    disabled?: boolean | undefined;
}
export declare function SelectField<T extends string>(props: {
    label: string;
    value: T;
    options: readonly FieldOption<T>[];
    disabled?: boolean | undefined;
    hideLabel?: boolean | undefined;
    size?: 'md' | 'sm' | undefined;
    inline?: boolean | undefined;
    ariaLabel?: string | undefined;
    className?: string | undefined;
    triggerDetail?: boolean | undefined;
    onChange: (value: T) => void;
}): JSX.Element;
export type WriteOutcome = 'written' | 'updated' | 'pending' | 'skipped' | 'partial' | 'unfinished';
export declare function writeOutcome(action: string): WriteOutcome;
export declare function WriteReceipt(props: {
    action?: string | undefined;
    summary?: string | undefined;
    error?: string | undefined;
    unembedded?: boolean | undefined;
    embeddingManaged?: boolean | undefined;
    t?: MnemonTranslate | undefined;
    onView?: (() => void) | undefined;
    viewLabel?: string | undefined;
}): JSX.Element;
export declare function TaskAgentTag(props: {
    available: boolean;
    t?: MnemonTranslate | undefined;
}): JSX.Element;
