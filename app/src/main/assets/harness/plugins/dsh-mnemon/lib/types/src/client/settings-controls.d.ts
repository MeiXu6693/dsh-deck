import { type JSX, type ReactNode } from 'react';
export declare const MEMORY_SETTINGS_CLASS_NAMES: readonly ["configFeedback", "editor", "editorHeading", "editorNote", "embeddingFillOutcome", "embeddingSpaceCount", "embeddingSpaceName", "embeddingSpaceState", "embeddingSpaces", "embeddingTest", "error", "fieldGrid", "groupCallout", "memoryConfigFooter", "packSuccess", "panelHeading", "panelNote", "panelSection", "providerBoolean", "providerChevron", "providerDisclosure", "providerEnableControl", "providerFieldControl", "providerIdentity", "providerInlineBody", "providerList", "providerLoadError", "providerLocationField", "providerMark", "providerRow", "providerRowHeader", "providerScopeTag", "providerSecretInput", "providerSecretVisibility", "providerServiceFooter", "providerServiceForm", "providerServiceLocation", "providerServicePrompt", "providerSettingsGrid", "providerState", "providerTarget", "providerToggle", "providerToggleError", "scopeChanging", "visuallyHidden"];
export type MemorySettingsClass = typeof MEMORY_SETTINGS_CLASS_NAMES[number];
export declare const memorySettingsStyles: Readonly<Record<MemorySettingsClass, string>>;
export interface SettingOption<T extends string> {
    value: T;
    label: string;
    detail?: string;
    disabled?: boolean;
}
export declare function SettingRow(props: {
    title: string;
    titleId?: string | undefined;
    badge?: ReactNode;
    hint?: ReactNode;
    htmlFor?: string | undefined;
    children?: ReactNode;
    stacked?: boolean | undefined;
    target?: string | undefined;
}): JSX.Element;
export declare function SettingSelect<T extends string>(props: {
    labelledBy: string;
    value: T;
    options: readonly SettingOption<T>[];
    disabled?: boolean | undefined;
    onChange: (value: T) => void;
}): JSX.Element;
export declare function SelectRow<T extends string>(props: {
    id: string;
    label: string;
    hint?: string | undefined;
    value: T;
    options: readonly SettingOption<T>[];
    disabled?: boolean | undefined;
    target?: string | undefined;
    onChange: (value: T) => void;
}): JSX.Element;
export declare function ToggleRow(props: {
    id: string;
    label: string;
    titleId?: string | undefined;
    badge?: ReactNode;
    hint: string;
    checked: boolean;
    disabled: boolean;
    ariaLabel?: string | undefined;
    note?: ReactNode;
    target?: string | undefined;
    onChange: (value: boolean) => void;
}): JSX.Element;
export declare function AdvancedSection(props: {
    title: ReactNode;
    hint?: ReactNode;
    badge?: ReactNode;
    defaultOpen?: boolean | undefined;
    section?: string | undefined;
    activeSection?: string | undefined;
    className?: string | undefined;
    children: ReactNode;
}): JSX.Element;
