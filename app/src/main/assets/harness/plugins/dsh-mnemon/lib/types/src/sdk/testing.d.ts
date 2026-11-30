import { Context, type Plugin } from '@deepseek-ai/cordis';
import { DEFAULT_MEMORY_VIEW_BUDGET } from '../core/contracts/index.ts';
import type { ComposableMemoryView, MemoryActionOffer, MemoryCapability, MemoryCompositionEvaluationReport, MemoryEvidence, MemoryJsonValue, MemoryMutationReceipt, MemoryOperationScope, MemoryPackageProvenance, MemorySourceManagementCatalog, MemorySourceManagementRequest, MemorySourceManagementResult, MemorySourceManifest, MemoryViewRequest } from '../core/contracts/index.ts';
export interface MemoryTestEntry<C> {
    instanceId: string;
    config?: C;
}
export interface MemoryTestTurn {
    readonly view: ComposableMemoryView;
    executeRoute(routeId: string, input: MemoryJsonValue, signal?: AbortSignal): Promise<MemoryEvidence>;
    executeAction(offerId: string, input: MemoryJsonValue, authorize: (offer: MemoryActionOffer) => boolean | Promise<boolean>, signal?: AbortSignal): Promise<MemoryMutationReceipt>;
    release(): void;
}
export interface MemoryTestSource {
    readonly sourceInstanceKey: string;
    readonly manifest: MemorySourceManifest;
    readonly provenance: MemoryPackageProvenance;
}
export interface MemoryTestOptions {
    strategyInstanceKey?: string;
    strategyTypeId?: string;
    strategyFallback?: 'sole-strategy';
    sourceConfiguration?: (source: MemoryTestSource) => Readonly<Record<string, MemoryJsonValue>>;
    sourceCapabilities?: (source: MemoryTestSource) => readonly MemoryCapability[];
    now?: () => Date;
    sourceTimeoutMs?: number;
}
export interface MemoryTestDiagnostics {
    servingGenerationId?: string;
    drainingGenerationIds: string[];
    evaluation: MemoryCompositionEvaluationReport;
}
export interface MemoryTestManagementClient {
    readonly sourceInstanceKey: string;
    readonly revision: string;
    read(operation: string, input?: MemoryJsonValue): Promise<MemorySourceManagementResult>;
    mutate(operation: string, input: MemoryJsonValue, options: {
        confirmed: true;
        expectedRevision?: string;
    }): Promise<MemorySourceManagementResult>;
}
export declare class MemoryCompositionRunner {
    #private;
    readonly context: Context;
    constructor(options?: MemoryTestOptions);
    mount<C>(plugin: Plugin.Object<C>, entry: MemoryTestEntry<C>): Promise<() => Promise<void>>;
    beginTurn(request?: Partial<MemoryViewRequest>, signal?: AbortSignal): Promise<MemoryTestTurn>;
    inspect(): MemoryTestDiagnostics;
    managementCatalog(scope?: MemoryOperationScope): Promise<MemorySourceManagementCatalog>;
    executeManagement(request: MemorySourceManagementRequest): Promise<MemorySourceManagementResult>;
    managementClient(sourceInstanceKey: string, scopeValue?: MemoryViewRequest['scope']): Promise<MemoryTestManagementClient>;
    dispose(): Promise<void>;
}
export { DEFAULT_MEMORY_VIEW_BUDGET };
export declare function loadMemoryClientArtifact<T extends object = Record<string, unknown>>(path: string | URL, dependencies: Readonly<Record<string, unknown>>): T;
