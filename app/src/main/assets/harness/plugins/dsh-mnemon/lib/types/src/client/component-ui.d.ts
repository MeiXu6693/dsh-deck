import { type ReactNode } from 'react';
import type { MemoryJsonValue } from "../core/contracts/index.js";
export declare const MNEMON_COMPONENT_SETTINGS_SLOT: "mnemon.component.settings";
export declare const MNEMON_COMPONENT_FALLBACK_PRIORITY = 100;
export declare function supportsMemoryComponentSettingsSection(packageName: string, section: string): boolean;
export declare const MNEMON_COMPONENT_STATUS_SLOT: "mnemon.component.status";
type ComponentRegion = typeof MNEMON_COMPONENT_SETTINGS_SLOT | typeof MNEMON_COMPONENT_STATUS_SLOT;
export interface MemoryComponentSettingsProps {
    component: {
        packageName: string;
        label: string;
        enabled: boolean;
    };
    writable: boolean;
    language: string;
    sessionId?: string;
    workspace?: {
        id: string;
        label?: string;
    };
    section?: string | undefined;
    host?: MemoryComponentHost;
}
export interface MemoryComponentConfigurationSnapshot {
    status: 'loading' | 'ready' | 'unavailable';
    value?: Readonly<Record<string, unknown>>;
    revision?: number;
    writable: boolean;
}
export interface MemoryComponentHost {
    configuration: {
        getSnapshot(): MemoryComponentConfigurationSnapshot;
        subscribe(listener: () => void): () => void;
        set(key: string, value: MemoryJsonValue): Promise<void>;
    };
    operations?: {
        read(operation: string, input?: MemoryJsonValue): Promise<unknown>;
        write(operation: string, input: MemoryJsonValue): Promise<unknown>;
    };
    changed(): void;
    readonly retained: Map<string, unknown>;
}
export type MemoryComponentSettingsComponent = (props: MemoryComponentSettingsProps) => ReactNode;
export interface MemoryComponentStatusProps {
    component: {
        packageName: string;
        label: string;
        enabled: boolean;
    };
    language: string;
    sessionId?: string;
    workspace?: {
        id: string;
        label?: string;
    };
}
export type MemoryComponentStatusComponent = (props: MemoryComponentStatusProps) => ReactNode;
export interface MemoryComponentUIContribution {
    packageName: string;
    settings?: MemoryComponentSettingsComponent;
    status?: MemoryComponentStatusComponent;
}
export interface MemoryComponentUIContext {
    slots: {
        inject(name: ComponentRegion, setup: () => () => void): () => void;
        register(options: {
            name: typeof MNEMON_COMPONENT_SETTINGS_SLOT;
            key: string;
        }, component: MemoryComponentSettingsComponent): () => void;
        register(options: {
            name: typeof MNEMON_COMPONENT_STATUS_SLOT;
            key: string;
        }, component: MemoryComponentStatusComponent): () => void;
    };
}
export declare function installMemoryComponentUI(ctx: MemoryComponentUIContext, contribution: MemoryComponentUIContribution): () => void;
export declare function installMemoryComponentFallbackUI(ctx: MemoryComponentUIContext, contribution: MemoryComponentUIContribution): () => void;
interface ComponentRegionDirectoryContext {
    slots: {
        getVersion(name: ComponentRegion): number;
        entriesOfSlot(name: ComponentRegion): readonly {
            options: {
                key?: string;
            };
        }[];
        subscribe(name: ComponentRegion, listener: () => void): () => void;
    };
}
export interface ComponentRegionDirectory {
    getSnapshot(): ReadonlySet<string>;
    subscribe(listener: () => void): () => void;
}
export type ComponentSettingsDirectory = ComponentRegionDirectory;
export declare function createComponentRegionDirectory(ctx: ComponentRegionDirectoryContext, region: ComponentRegion): ComponentRegionDirectory;
export declare function createComponentSettingsDirectory(ctx: ComponentRegionDirectoryContext): ComponentSettingsDirectory;
interface ComponentRegionEntriesContext {
    slots: {
        entriesOfSlot(name: ComponentRegion): readonly {
            component: unknown;
            options: {
                key?: string;
            };
        }[];
    };
}
export declare function renderComponentRegion<P extends object>(ctx: ComponentRegionEntriesContext, region: ComponentRegion, packageName: string, props: P): ReactNode;
export {};
