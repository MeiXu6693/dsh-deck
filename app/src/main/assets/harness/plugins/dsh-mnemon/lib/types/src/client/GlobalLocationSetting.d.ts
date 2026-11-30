import type { JSX, ReactNode } from 'react';
interface GlobalLocationSettingProps {
    name: string;
    ariaLabel: string;
    label: string;
    hint: ReactNode;
    defaultLabel: string;
    customLabel: string;
    custom: boolean;
    workspace: boolean;
    disabled: boolean;
    className?: string | undefined;
    children?: ReactNode;
    onChange: (custom: boolean) => void;
    onInteract?: (() => void) | undefined;
}
export declare function GlobalLocationSetting(props: GlobalLocationSettingProps): JSX.Element;
export {};
