import { type JSX, type ReactNode } from 'react';
import { type StateDotState } from '@deepseek-ai/dsh-client-ui-primitives';
export interface MnemonToast {
    text: string;
    tone: 'success' | 'warning' | 'info';
    actions?: ReadonlyArray<{
        label: string;
        run: () => void;
    }>;
}
export declare function useToast(): {
    show: (toast: MnemonToast) => void;
    element: ReactNode;
};
export declare function Reveal({ children, className }: {
    children: ReactNode;
    className?: string | undefined;
}): JSX.Element | null;
export declare const TARGET = "data-mnemon-target";
export declare function locate(root: HTMLElement | null, targets: readonly string[], options?: {
    scroll?: boolean;
}): void;
export type MnemonTone = StateDotState;
export declare function Callout(props: {
    tone: MnemonTone;
    title: ReactNode;
    children?: ReactNode;
    actions?: ReactNode;
    className?: string | undefined;
    live?: boolean;
}): JSX.Element;
export declare function ActionButton(props: {
    label: string;
    pendingLabel?: string;
    pending?: boolean;
    disabled?: boolean;
    primary?: boolean;
    ariaLabel?: string;
    onClick: () => void;
}): JSX.Element;
